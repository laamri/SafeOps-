package ma.ensa.appointmentservice.booking;

import ma.ensa.appointmentservice.domain.Appointment;
import ma.ensa.appointmentservice.domain.AppointmentRepository;
import ma.ensa.appointmentservice.domain.AppointmentStatus;
import ma.ensa.tiko.context.OrganizationEmails;
import ma.ensa.tiko.context.OrganizationStanding;
import ma.ensa.tiko.context.PublicSiteCard;
import ma.ensa.tiko.context.PublicTokens;
import ma.ensa.tiko.context.RateLimiter;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantDatabase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Public booking (customers have no account). The customer reaches a queue by the public code of
 * its QR code, picks a free slot and gives an e-mail address; the confirmation e-mail (through the
 * platform's outbox) carries a management link with a random token, from which the appointment is
 * cancelled or moved. Only the token's SHA-256 is stored.
 *
 * <p>Rules: the organization's REAL status is asked at each booking, cancellation and move (fail
 * closed, one neutral UNAVAILABLE answer); a limited number of active appointments per e-mail in one
 * organization; one appointment per queue and slot (bookings of a queue are serialized); bookings
 * per client IP are rate limited. Appointments are in every plan: no module locks booking itself,
 * and the reminder e-mails stay a Pro module (ReminderJob).
 */
@Service
@Transactional
public class PublicBookingService {

    static final ZoneId ZONE = ZoneId.of("Africa/Casablanca");
    static final Pattern EMAIL = Pattern.compile("[^@\\s]{1,64}@[^@\\s]{1,189}\\.[^@\\s.]{2,}");
    static final int HORIZON_DAYS = 30;
    private static final Logger log = LoggerFactory.getLogger(PublicBookingService.class);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.FRENCH);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    public record Slot(Instant startsAt, String day, String time) {
    }

    /** state: OPEN, or UNAVAILABLE (one neutral answer: nothing else is given). */
    public record SlotsView(String code, String state, int slotMinutes, List<Slot> slots) {
    }

    /** What the customer sees from the link. token: given once, at booking; null afterwards. */
    public record PublicAppointmentView(String token, Instant startsAt, String reason, AppointmentStatus status, String customerName,
                                        String email, String queueName, String queueCode, boolean canChange,
                                        String organizationType, String siteName, String city, String address, String shortName,
                                        String color, String tint) {
    }

    public record BookingRequest(String email, String name, Instant startsAt, String reason) {
    }

    private final AppointmentRepository appointments;
    private final QueueDirectory queues;
    private final PublicSiteCard.Source cards;
    private final OrganizationStanding.Source standing;
    private final OrganizationEmails emails;
    private final TenantDatabase tenants;
    private final RateLimiter limits;
    private final Clock clock;
    private final String appUrl;
    private final int perEmail;
    private final int bookingsPerIp;
    private final int readsPerIp;

    public PublicBookingService(AppointmentRepository appointments, QueueDirectory queues, PublicSiteCard.Source cards,
                                OrganizationStanding.Source standing, OrganizationEmails emails, TenantDatabase tenants, RateLimiter limits,
                                Optional<Clock> clock,
                                @Value("${tiko.public.app-url:http://localhost:5173}") String appUrl,
                                @Value("${tiko.public.appointments-per-email:3}") int perEmail,
                                @Value("${tiko.public.bookings-per-ip:5}") int bookingsPerIp,
                                @Value("${tiko.public.reads-per-ip-per-minute:120}") int readsPerIp) {
        this.appointments = appointments;
        this.queues = queues;
        this.cards = cards;
        this.standing = standing;
        this.emails = emails;
        this.tenants = tenants;
        this.limits = limits;
        this.clock = clock.orElse(Clock.systemUTC());
        this.appUrl = appUrl.endsWith("/") ? appUrl.substring(0, appUrl.length() - 1) : appUrl;
        this.perEmail = perEmail;
        this.bookingsPerIp = bookingsPerIp;
        this.readsPerIp = readsPerIp;
    }

    static TenantContext inside(String organizationId, String siteId) {
        return new TenantContext("customer", "", organizationId, "", "CUSTOMER", List.of(siteId), false);
    }

    static final TenantContext CUSTOMER = new TenantContext("customer", "", "", "", "CUSTOMER", List.of(), false);

    // ---------------------------------------------------------------- booking (public code)

    @Transactional(readOnly = true)
    public SlotsView slots(String code, LocalDate from, int days, String clientIp) {
        read(clientIp);
        QueueDirectory.Queue queue = queue(code);
        if (!available(queue)) {
            return new SlotsView(code, "UNAVAILABLE", 0, List.of());
        }
        return new SlotsView(code, "OPEN", slotMinutes(queue), free(queue, from, days, null));
    }

    public PublicAppointmentView book(String code, BookingRequest request, String clientIp) {
        String email = request.email() == null ? "" : request.email().trim();
        if (!EMAIL.matcher(email).matches() || email.length() > 254 || request.startsAt() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID");
        }
        QueueDirectory.Queue queue = queue(code);
        if (!available(queue)) {
            throw unavailable();
        }
        if (!limits.tryAcquire("booking-ip:" + clientIp, bookingsPerIp, Duration.ofMinutes(10))) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED");
        }
        String name = request.name() == null || request.name().isBlank() ? null : request.name().trim();
        if (name != null && name.length() > 120) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID");
        }
        String reason = request.reason() == null || request.reason().isBlank() ? "Rendez-vous" : request.reason().trim();
        if (reason.length() > 500) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID");
        }
        String token = PublicTokens.newToken();
        PublicSiteCard card = cardOrNull(queue);
        Appointment booked = tenants.as(inside(queue.organizationId(), queue.siteId()), "", () -> {
            appointments.lockQueue(queue.queueId());
            requireFreeSlot(queue, request.startsAt(), null);
            if (appointments.countActiveByEmail(email, clock.instant()) >= perEmail) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "APPOINTMENT_LIMIT");
            }
            Appointment a = new Appointment(queue.organizationId(), queue.siteId(), queue.queueId(), request.startsAt(), reason, name);
            a.setCustomerEmail(email);
            a.bookedPublicly(PublicTokens.hash(token), code);
            Appointment saved = appointments.saveAndFlush(a);
            send(queue, card, saved, token, "Votre rendez-vous est confirmé", "Votre rendez-vous est confirmé");
            return saved;
        });
        return view(booked, token, queue, card, true);
    }

    // ---------------------------------------------------------------- the management link (token)

    @Transactional(readOnly = true)
    public PublicAppointmentView byToken(String token, String clientIp) {
        read(clientIp);
        Appointment a = byHash(token);
        QueueDirectory.Queue queue = queueOrNull(a.getQueueCode());
        boolean canChange = a.getStatus() == AppointmentStatus.BOOKED && a.getStartsAt().isAfter(clock.instant())
                && acceptsNewWork(a.getOrganizationId(), a.getSiteId());
        return view(a, null, queue, queue == null ? null : cardOrNull(queue), canChange);
    }

    @Transactional(readOnly = true)
    public SlotsView slotsForMove(String token, LocalDate from, int days, String clientIp) {
        read(clientIp);
        Appointment a = byHash(token);
        QueueDirectory.Queue queue = queueOrNull(a.getQueueCode());
        if (queue == null || !available(queue) || a.getStatus() != AppointmentStatus.BOOKED) {
            return new SlotsView(a.getQueueCode(), "UNAVAILABLE", 0, List.of());
        }
        return new SlotsView(a.getQueueCode(), "OPEN", slotMinutes(queue), free(queue, from, days, a.getId()));
    }

    public PublicAppointmentView cancel(String token, String clientIp) {
        read(clientIp);
        Appointment found = byHash(token);
        if (!acceptsNewWork(found.getOrganizationId(), found.getSiteId())) {
            throw unavailable();
        }
        Appointment cancelled = tenants.as(inside(found.getOrganizationId(), found.getSiteId()), "", () -> {
            Appointment a = appointments.findById(found.getId()).orElseThrow(PublicBookingService::notFound);
            if (!a.getStartsAt().isAfter(clock.instant())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "INVALID_TRANSITION");
            }
            try {
                a.cancel();
            } catch (IllegalStateException e) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "INVALID_TRANSITION");
            }
            return appointments.saveAndFlush(a);
        });
        QueueDirectory.Queue queue = queueOrNull(cancelled.getQueueCode());
        return view(cancelled, null, queue, queue == null ? null : cardOrNull(queue), false);
    }

    public PublicAppointmentView move(String token, Instant newStart, String clientIp) {
        read(clientIp);
        if (newStart == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID");
        }
        Appointment found = byHash(token);
        QueueDirectory.Queue queue = queueOrNull(found.getQueueCode());
        if (queue == null || !available(queue)) {
            throw unavailable();
        }
        PublicSiteCard card = cardOrNull(queue);
        Appointment moved = tenants.as(inside(found.getOrganizationId(), found.getSiteId()), "", () -> {
            appointments.lockQueue(queue.queueId());
            Appointment a = appointments.findById(found.getId()).orElseThrow(PublicBookingService::notFound);
            if (a.getStatus() != AppointmentStatus.BOOKED || !a.getStartsAt().isAfter(clock.instant())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "INVALID_TRANSITION");
            }
            requireFreeSlot(queue, newStart, a.getId());
            a.moveTo(newStart);
            Appointment saved = appointments.saveAndFlush(a);
            send(queue, card, saved, null, "Votre rendez-vous a été déplacé", "Votre rendez-vous a été déplacé");
            return saved;
        });
        return view(moved, null, queue, card, true);
    }

    // ---------------------------------------------------------------- slots

    static int slotMinutes(QueueDirectory.Queue queue) {
        int rounded = (int) Math.ceil(Math.max(1, queue.avgServiceMinutes()) / 5.0) * 5;
        return Math.max(10, Math.min(60, rounded));
    }

    /** Free slots from {@code from} for {@code days} days (at most 30 days ahead), never in the next 30 minutes. */
    private List<Slot> free(QueueDirectory.Queue queue, LocalDate from, int days, UUID ignoring) {
        LocalDate today = LocalDate.now(clock.withZone(ZONE));
        LocalDate first = from == null || from.isBefore(today) ? today : from;
        LocalDate last = first.plusDays(Math.max(1, Math.min(days, 31)) - 1);
        if (last.isAfter(today.plusDays(HORIZON_DAYS))) {
            last = today.plusDays(HORIZON_DAYS);
        }
        if (first.isAfter(last)) {
            return List.of();
        }
        Instant earliest = clock.instant().plus(Duration.ofMinutes(30));
        Instant rangeStart = first.atStartOfDay(ZONE).toInstant();
        Instant rangeEnd = last.plusDays(1).atStartOfDay(ZONE).toInstant();
        Set<Instant> taken = new HashSet<>();
        tenants.as(inside(queue.organizationId(), queue.siteId()), "", () -> {
            appointments.findByQueueIdAndStatusAndStartsAtBetween(queue.queueId(), AppointmentStatus.BOOKED, rangeStart, rangeEnd).stream()
                    .filter(a -> !a.getId().equals(ignoring)).forEach(a -> taken.add(a.getStartsAt()));
            return null;
        });
        Map<Integer, List<QueueDirectory.Queue.Hours>> week = week(queue);
        int minutes = slotMinutes(queue);
        List<Slot> slots = new ArrayList<>();
        for (LocalDate day = first; !day.isAfter(last); day = day.plusDays(1)) {
            for (QueueDirectory.Queue.Hours h : week.getOrDefault(day.getDayOfWeek().getValue(), List.of())) {
                int open = h.opensAt().toSecondOfDay() / 60;
                int close = h.closesAt().toSecondOfDay() / 60;
                for (int m = open; m + minutes <= close; m += minutes) {
                    ZonedDateTime at = day.atTime(LocalTime.ofSecondOfDay(m * 60L)).atZone(ZONE);
                    Instant start = at.toInstant();
                    if (!start.isBefore(earliest) && !taken.contains(start)) {
                        slots.add(new Slot(start, day.toString(), TIME.format(at)));
                    }
                }
            }
        }
        return slots;
    }

    /** The queue's weekly hours; without any, the site's opening hours from Monday to Saturday. */
    private Map<Integer, List<QueueDirectory.Queue.Hours>> week(QueueDirectory.Queue queue) {
        Map<Integer, List<QueueDirectory.Queue.Hours>> week = new TreeMap<>();
        if (queue.hours() != null && !queue.hours().isEmpty()) {
            queue.hours().forEach(h -> week.computeIfAbsent(h.dayOfWeek(), d -> new ArrayList<>()).add(h));
            return week;
        }
        PublicSiteCard card = cardOrNull(queue);
        if (card == null || card.opensAt() == null || card.closesAt() == null) {
            return week;
        }
        LocalTime opens = LocalTime.parse(card.opensAt());
        LocalTime closes = LocalTime.parse(card.closesAt());
        for (int day = 1; day <= 6; day++) {
            week.put(day, List.of(new QueueDirectory.Queue.Hours(day, opens, closes)));
        }
        return week;
    }

    /** The requested start is one of the free slots of its day (inside the hours, on the grid, in the future, not taken). */
    private void requireFreeSlot(QueueDirectory.Queue queue, Instant start, UUID ignoring) {
        LocalDate day = start.atZone(ZONE).toLocalDate();
        boolean free = free(queue, day, 1, ignoring).stream().anyMatch(s -> s.startsAt().equals(start));
        if (!free) {
            boolean takenBySomeone = appointments.existsByQueueIdAndStatusAndStartsAt(queue.queueId(), AppointmentStatus.BOOKED, start);
            throw new ResponseStatusException(HttpStatus.CONFLICT, takenBySomeone ? "SLOT_TAKEN" : "INVALID");
        }
    }

    // ---------------------------------------------------------------- helpers

    private void read(String clientIp) {
        if (!limits.tryAcquire("read-ip:" + clientIp, readsPerIp, Duration.ofMinutes(1))) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED");
        }
    }

    private QueueDirectory.Queue queue(String code) {
        if (code == null || code.isBlank() || code.length() > 32 || !code.matches("[A-Za-z0-9_-]+")) {
            throw notFound();
        }
        try {
            QueueDirectory.Queue queue = queues.byCode(code);
            if (queue == null || queue.queueId() == null) {
                throw notFound();
            }
            return queue;
        } catch (QueueDirectory.Unavailable e) {
            log.warn("public booking: {}", e.getMessage());
            throw unavailable();
        }
    }

    private QueueDirectory.Queue queueOrNull(String code) {
        try {
            return code == null ? null : queue(code);
        } catch (ResponseStatusException e) {
            return null;
        }
    }

    private boolean available(QueueDirectory.Queue queue) {
        return acceptsNewWork(queue.organizationId(), queue.siteId());
    }

    private boolean acceptsNewWork(String organizationId, String siteId) {
        try {
            return standing.standing(organizationId, siteId).acceptsNewWork();
        } catch (OrganizationStanding.StandingUnavailableException e) {
            return false;
        }
    }

    private PublicSiteCard cardOrNull(QueueDirectory.Queue queue) {
        try {
            return cards.card(queue.organizationId(), queue.siteId());
        } catch (OrganizationStanding.StandingUnavailableException e) {
            return null;
        }
    }

    private Appointment byHash(String token) {
        if (!PublicTokens.wellFormed(token)) {
            throw notFound();
        }
        String hash = PublicTokens.hash(token);
        return tenants.as(CUSTOMER, hash, () -> appointments.findByManageHash(hash).orElseThrow(PublicBookingService::notFound));
    }

    private void send(QueueDirectory.Queue queue, PublicSiteCard card, Appointment a, String token, String subject, String heading) {
        if (a.getCustomerEmail() == null) {
            return;
        }
        ZonedDateTime at = a.getStartsAt().atZone(ZONE);
        String where = (card == null ? "" : card.siteName() + (card.address() == null ? "" : ", " + card.address()) + " - ") + queue.queueName();
        String body = "Bonjour" + (a.getCustomerName() == null ? "" : " " + a.getCustomerName()) + ",\n\n"
                + heading + " : " + DAY.format(at) + " à " + TIME.format(at) + ".\n" + where + "\n\n"
                + (token == null ? "Le lien reçu à la réservation reste valable pour l’annuler ou le déplacer.\n"
                : "Pour l’annuler ou le déplacer : " + appUrl + "/rdv/" + token + "\nCe lien est personnel : ne le transférez pas.\n");
        try {
            emails.send(a.getOrganizationId(), a.getCustomerEmail(), subject, body);
        } catch (RuntimeException e) {
            // the appointment stands; the page shows the link as well
            log.warn("confirmation e-mail of an appointment not queued: {}", e.getMessage());
        }
    }

    private PublicAppointmentView view(Appointment a, String token, QueueDirectory.Queue queue, PublicSiteCard card, boolean canChange) {
        return new PublicAppointmentView(token, a.getStartsAt(), a.getReason(), a.getStatus(), a.getCustomerName(), a.getCustomerEmail(),
                queue == null ? null : queue.queueName(), a.getQueueCode(), canChange,
                card == null ? null : card.organizationType(), card == null ? null : card.siteName(), card == null ? null : card.city(),
                card == null ? null : card.address(), card == null ? null : card.shortName(), card == null ? null : card.color(),
                card == null ? null : card.tint());
    }

    static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "UNAVAILABLE");
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "NOT_FOUND");
    }
}
