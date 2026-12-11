package ma.ensa.appointmentservice.domain;

import ma.ensa.appointmentservice.web.PublicBookingController.Booking;
import ma.ensa.appointmentservice.web.PublicBookingController.BookingRequest;
import ma.ensa.appointmentservice.web.PublicBookingController.PublicAppointment;
import ma.ensa.appointmentservice.web.PublicBookingController.Slots;
import ma.ensa.tiko.context.OrganizationEmailNotice;
import ma.ensa.tiko.context.TenantContext;
import org.springframework.context.ApplicationEventPublisher;
import ma.ensa.tiko.context.TenantDatabase;
import ma.ensa.tiko.context.TenantContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
@Transactional
public class PublicBookingService {
    private static final ZoneId ZONE = ZoneId.of("Africa/Casablanca");
    private static final TenantContext LOOKUP = inside("", "");
    private final BookingQueueClient queues;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final AppointmentRepository appointments;
    private final SlotCapacity capacity;
    private final TenantDatabase tenants;
    private final ApplicationEventPublisher events;

    public PublicBookingService(BookingQueueClient queues, AppointmentRepository appointments, SlotCapacity capacity,
                                TenantDatabase tenants, ApplicationEventPublisher events, org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.queues = queues;
        this.appointments = appointments;
        this.capacity = capacity;
        this.tenants = tenants;
        this.events = events;
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public Slots slots(String code, LocalDate day) {
        var queue = queues.get(code);
        Instant now = Instant.now();
        validateDate(day, now);
        Instant from = day.atStartOfDay(ZONE).toInstant();
        Instant to = day.plusDays(1).atStartOfDay(ZONE).toInstant();
        return tenants.as(inside(queue.organizationId(), queue.siteId()), "", () -> {
            var booked = capacity.workload(queue, from, to);
            var available = scheduled(queue, day, now).stream()
                    .filter(slot -> capacity.canFit(queue, booked, slot))
                    .toList();
            return new Slots(queue.name(), available, queue.color());
        });
    }

    public Booking book(String code, BookingRequest request) {
        return book(code, request, null);
    }

    public PublicAppointment bookForCitizen(String code, BookingRequest request) {
        return book(code, request, citizen()).appointment();
    }

    private Booking book(String code, BookingRequest request, TenantContext owner) {
        var queue = queues.get(code);
        if (owner != null && owner.hasOrganization() && !owner.organizationId().equals(queue.organizationId())) throw notFound();
        Instant now = Instant.now();
        LocalDate day = request.startsAt().atZone(ZONE).toLocalDate();
        validateDate(day, now);
        if (!scheduled(queue, day, now).contains(request.startsAt())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "SLOT_UNAVAILABLE");
        }
        return tenants.as(inside(queue.organizationId(), queue.siteId()), "", () -> {
            capacity.reserve(queue, request.startsAt());
            Appointment appointment = new Appointment(queue.organizationId(), queue.siteId(), queue.id(),
                    request.startsAt(), request.reason() == null ? "" : request.reason().strip(), request.name().strip());
            appointment.setCustomerEmail(request.email().strip());
            appointment.setBookedServiceName(queue.name());
            appointment.setExpectedDurationMinutes(queue.duration());
            UUID token = null;
            if (owner == null) {
                token = appointment.issueBookingToken();
            } else {
                appointment.assignCitizen(owner.subject());
            }
            appointments.saveAndFlush(appointment);
            var localTime = appointment.getStartsAt().atZone(ZONE)
                    .format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy 'à' HH:mm"));
            events.publishEvent(new OrganizationEmailNotice(queue.organizationId(), appointment.getCustomerEmail(),
                    "Votre rendez-vous est confirmé",
                    queue.name() + " : " + localTime + " (heure de Casablanca). "
                            + (owner == null ? "Conservez votre lien privé de réservation." : "Retrouvez le rendez-vous dans votre espace citoyen.")));
            return new Booking(token, view(appointment));
        });
    }

    @Transactional(readOnly = true)
    public PublicAppointment find(String token) {
        var location = location(token);
        return tenants.as(inside(location.getOrganizationId(), location.getSiteId()), "", () ->
                view(appointments.findById(location.getId()).orElseThrow(PublicBookingService::notFound)));
    }

    @Transactional(readOnly = true)
    public List<PublicAppointment> mine() {
        return appointments.findByOwnerSubjectOrderByStartsAtDesc(citizen().subject()).stream()
                .map(PublicBookingService::view).toList();
    }

    @Transactional(readOnly = true)
    public Slots slotsOwned(UUID id, LocalDate day) {
        var location = ownedLocation(id);
        Instant now = Instant.now();
        validateDate(day, now);
        return tenants.as(inside(location.getOrganizationId(), location.getSiteId()), "", () -> {
            var booking = appointments.findById(id).orElseThrow(PublicBookingService::notFound);
            checkReschedulable(booking, now);
            var queue = queues.getForStaff(booking.getQueueId(), location.getOrganizationId(), location.getSiteId());
            var others = capacity.workload(queue, day.atStartOfDay(ZONE).toInstant(), day.plusDays(1).atStartOfDay(ZONE).toInstant())
                    .stream().filter(row -> !id.equals(row.id())).toList();
            return new Slots(queue.name(), scheduled(queue, day, now).stream()
                    .filter(slot -> capacity.canFit(queue, others, slot)).toList(), queue.color());
        });
    }

    public PublicAppointment rescheduleOwned(UUID id, Instant startsAt) {
        var location = ownedLocation(id);
        Instant now = Instant.now();
        LocalDate day = startsAt.atZone(ZONE).toLocalDate();
        validateDate(day, now);
        return tenants.as(inside(location.getOrganizationId(), location.getSiteId()), "", () -> {
            var booking = appointments.findByIdForUpdate(id).orElseThrow(PublicBookingService::notFound);
            checkReschedulable(booking, now);
            if (booking.getStartsAt().equals(startsAt)) return view(booking);
            var queue = queues.getForStaff(booking.getQueueId(), location.getOrganizationId(), location.getSiteId());
            if (!scheduled(queue, day, now).contains(startsAt)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "SLOT_UNAVAILABLE");
            }
            capacity.reserve(queue, startsAt, id);
            booking.reschedule(startsAt, queue.duration());
            appointments.flush();
            return view(booking);
        });
    }

    private static void checkReschedulable(Appointment booking, Instant now) {
        if (booking.getStatus() != AppointmentStatus.BOOKED || booking.getTicketId() != null || !booking.getStartsAt().isAfter(now)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "INVALID_TRANSITION");
        }
    }

    public PublicAppointment cancel(String token) {
        return cancel(location(token));
    }

    public PublicAppointment cancelOwned(UUID id) {
        return cancel(ownedLocation(id));
    }

    private PublicAppointment cancel(AppointmentRepository.BookingLocation location) {
        return tenants.as(inside(location.getOrganizationId(), location.getSiteId()), "", () -> {
            Appointment appointment = appointments.findByIdForUpdate(location.getId()).orElseThrow(PublicBookingService::notFound);
            if (appointment.getStatus() != AppointmentStatus.CANCELLED) {
                if (appointment.getTicketId() != null || !appointment.getStartsAt().isAfter(Instant.now())
                        || appointment.getStatus() != AppointmentStatus.BOOKED) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "INVALID_TRANSITION");
                }
                appointment.close(AppointmentStatus.CANCELLED);
                appointments.flush();
            }
            return view(appointment);
        });
    }

    public PublicAppointment checkIn(String token, String proof) {
        return checkIn(location(token), proof, null);
    }

    public PublicAppointment checkInOwned(UUID id, String proof) {
        return checkIn(ownedLocation(id), proof, null);
    }

    public PublicAppointment checkInAssisted(UUID id) {
        var caller = TenantContextHolder.require().requireRole(TenantContext.ORG_ADMIN, TenantContext.MANAGER);
        if (TenantContext.SUPPORT.equals(caller.role())) throw new ma.ensa.tiko.context.TenantAccessException(403, "FORBIDDEN");
        var location = appointments.findLocationById(id).orElseThrow(PublicBookingService::notFound);
        return checkIn(location, null, caller.subject());
    }

    private PublicAppointment checkIn(AppointmentRepository.BookingLocation location, String proof, String actor) {
        return tenants.as(inside(location.getOrganizationId(), location.getSiteId()), "", () -> {
            Appointment booking = appointments.findByIdForUpdate(location.getId()).orElseThrow(PublicBookingService::notFound);
            if (booking.getTicketId() != null) return view(booking);
            Instant now = Instant.now();
            if (booking.getStatus() != AppointmentStatus.BOOKED
                    || now.isBefore(booking.getStartsAt().minusSeconds(15 * 60))
                    || now.isAfter(booking.getStartsAt().plusSeconds(15 * 60))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "CHECK_IN_WINDOW");
            }
            booking.linkTicket(queues.arrive(booking, proof, actor));
            if (actor != null) jdbc.update("INSERT INTO appointment_assisted_arrival (appointment_id, actor) VALUES (?,?)", booking.getId(), actor);
            appointments.flush();
            return view(booking);
        });
    }

    private AppointmentRepository.BookingLocation ownedLocation(UUID id) {
        return appointments.findLocationByIdAndOwnerSubject(id, citizen().subject())
                .orElseThrow(PublicBookingService::notFound);
    }

    private static TenantContext citizen() {
        return TenantContextHolder.require().requireCitizen();
    }

    private AppointmentRepository.BookingLocation location(String token) {
        if (token.matches("[A-Za-z0-9_-]{43}")) {
            String hash = legacyTokenHash(token);
            return tenants.as(LOOKUP, hash, () ->
                    appointments.findLocationByLegacyManageHash(hash).orElseThrow(PublicBookingService::notFound));
        }
        if (!token.matches("(?i)[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")) throw notFound();
        UUID id = UUID.fromString(token);
        return tenants.as(LOOKUP, id.toString(), () ->
                appointments.findLocationByBookingToken(id).orElseThrow(PublicBookingService::notFound));
    }

    private static String legacyTokenHash(String token) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    static List<Instant> scheduled(BookingQueueClient.BookingQueue queue, LocalDate day, Instant now) {
        var result = new ArrayList<Instant>();
        for (var hours : queue.hours()) {
            if (hours.dayOfWeek() != day.getDayOfWeek().getValue()) continue;
            Instant open = day.atTime(hours.opensAt()).atZone(ZONE).toInstant();
            Instant close = day.atTime(hours.closesAt()).atZone(ZONE).toInstant();
            long seconds = queue.duration() * 60L;
            Instant start = queue.durationMinutes() == null ? SlotCapacity.slotAt(open) : open;
            if (start.isBefore(open)) start = start.plusSeconds(seconds);
            for (; !start.plusSeconds(seconds).isAfter(close); start = start.plusSeconds(seconds)) {
                if (start.isAfter(now)) result.add(start);
            }
        }
        return result;
    }

    private static void validateDate(LocalDate day, Instant now) {
        LocalDate today = now.atZone(ZONE).toLocalDate();
        if (day.isBefore(today) || day.isAfter(today.plusDays(30))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID");
        }
    }

    private static TenantContext inside(String org, String site) {
        return new TenantContext("customer", "", org, "", "CUSTOMER", List.of(site), false);
    }

    private static PublicAppointment view(Appointment appointment) {
        return new PublicAppointment(appointment.getId(), appointment.getStartsAt(), appointment.getStatus(), appointment.getTicketId(),
                appointment.getBookedServiceName());
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "NOT_FOUND");
    }
}
