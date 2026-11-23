package ma.ensa.queueservice.domain;

import ma.ensa.queueservice.web.Views.PublicQueueView;
import ma.ensa.queueservice.web.Views.PublicTicketView;
import ma.ensa.tiko.context.OrganizationStanding;
import ma.ensa.tiko.context.PublicSiteCard;
import ma.ensa.tiko.context.PublicTokens;
import ma.ensa.tiko.context.RateLimiter;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantDatabase;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The customer's side (no account): a queue reached by the random code of its QR code, a ticket
 * followed by a random token. Neither carries an organization or a site: both are derived here.
 *
 * <p>Every ticket creation asks platform-service for the organization's REAL status at that moment.
 * An organization that is SUSPENDED, CANCELLED or not yet paid, or a site kept read-only after a
 * downgrade, takes no new ticket, and existing tickets become read-only (followed, not cancelled).
 * The customer always gets the same neutral answer, UNAVAILABLE, whatever the reason. If the
 * platform cannot answer, nothing is created (fail closed).
 *
 * <p>Anti-abuse: tickets per client IP and per queue are rate limited, and one device holds at most
 * a few active tickets per queue. Reads by token are rate limited per IP.
 */
@Service
@Transactional
public class PublicQueueService {

    /** No caller: only the row matching the secret being looked up is visible (policy public_lookup). */
    static final TenantContext CUSTOMER = new TenantContext("customer", "", "", "", "CUSTOMER", List.of(), false);
    static final List<TicketStatus> ACTIVE = List.of(TicketStatus.WAITING, TicketStatus.CALLED);

    private final ServiceQueueRepository queues;
    private final TicketRepository tickets;
    private final WeeklyHoursRepository hours;
    private final TenantDatabase tenants;
    private final OrganizationStanding.Source standing;
    private final PublicSiteCard.Source cards;
    private final RateLimiter limits;
    private final Clock clock;
    private final Limits config;
    private final Map<String, CachedCard> cardCache = new ConcurrentHashMap<>();
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    private record CachedCard(PublicSiteCard card, long until) {
    }

    /** The anti-abuse limits (tiko.public.*), provisional values. */
    public record Limits(int ticketsPerIp, Duration ticketsPerIpWindow, int ticketsPerQueuePerMinute, int activeTicketsPerDevice,
                         int readsPerIpPerMinute) {
    }

    public PublicQueueService(ServiceQueueRepository queues, TicketRepository tickets, WeeklyHoursRepository hours, TenantDatabase tenants,
                              OrganizationStanding.Source standing, PublicSiteCard.Source cards, RateLimiter limits, java.util.Optional<Clock> clock,
                              @Value("${tiko.public.tickets-per-ip:10}") int ticketsPerIp,
                              @Value("${tiko.public.tickets-per-ip-window:PT10M}") Duration ticketsPerIpWindow,
                              @Value("${tiko.public.tickets-per-queue-per-minute:60}") int ticketsPerQueuePerMinute,
                              @Value("${tiko.public.active-tickets-per-device:2}") int activeTicketsPerDevice,
                              @Value("${tiko.public.reads-per-ip-per-minute:120}") int readsPerIpPerMinute) {
        this.queues = queues;
        this.tickets = tickets;
        this.hours = hours;
        this.tenants = tenants;
        this.standing = standing;
        this.cards = cards;
        this.limits = limits;
        this.clock = clock.orElse(Clock.systemUTC());
        this.config = new Limits(ticketsPerIp, ticketsPerIpWindow, ticketsPerQueuePerMinute, activeTicketsPerDevice, readsPerIpPerMinute);
    }

    /** The organization and site of one queue, as the customer's ticket is written: that site only. */
    static TenantContext inside(String organizationId, String siteId) {
        return new TenantContext("customer", "", organizationId, "", "CUSTOMER", List.of(siteId), false);
    }

    // ---------------------------------------------------------------- the queue (QR code)

    @Transactional(readOnly = true)
    public PublicQueueView queue(String code, String clientIp) {
        read(clientIp);
        ServiceQueue q = byCode(code);
        PublicSiteCard card = cardIfAvailable(q);
        if (card == null) {
            return PublicQueueView.unavailable(code);
        }
        long waiting = tenants.as(inside(q.getOrganizationId(), q.getSiteId()), "",
                () -> tickets.countByQueueIdAndStatus(q.getId(), TicketStatus.WAITING));
        return new PublicQueueView(code, q.isOpen() ? "OPEN" : "CLOSED", q.getName(), waiting, waiting * q.getAvgServiceMinutes(),
                card.organizationType(), card.siteName(), card.city(), card.address(), card.shortName(), card.color(), card.tint(),
                card.opensAt(), card.closesAt());
    }

    /**
     * A new ticket. The number comes from the queue row locked for update: two customers at the
     * same moment get two different numbers.
     *
     * @param device the random id the customer's browser keeps (optional; the IP stands in for it)
     */
    public PublicTicketView take(String code, String name, String email, String device, String clientIp) {
        ServiceQueue found = byCode(code);
        if (cardIfAvailable(found) == null) {
            throw unavailable();
        }
        if (!limits.tryAcquire("ticket-ip:" + clientIp, config.ticketsPerIp(), config.ticketsPerIpWindow())
                || !limits.tryAcquire("ticket-queue:" + found.getId(), config.ticketsPerQueuePerMinute(), Duration.ofMinutes(1))) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED");
        }
        String deviceHash = PublicTokens.hash("device:" + (device == null || device.isBlank() || device.length() > 64 ? "ip:" + clientIp : device));
        String token = PublicTokens.newToken();
        return tenants.as(inside(found.getOrganizationId(), found.getSiteId()), "", () -> {
            ServiceQueue q = queues.findByIdForUpdate(found.getId()).orElseThrow(PublicQueueService::notFound);
            // the row is locked now, but this transaction already loaded the queue (by its code):
            // read it again, or two customers would get the same number
            entityManager.refresh(q);
            if (!q.isOpen()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "QUEUE_CLOSED");
            }
            // counted under the queue's lock: two requests of one device cannot both pass
            if (tickets.countByQueueIdAndDeviceHashAndStatusIn(q.getId(), deviceHash, ACTIVE) >= config.activeTicketsPerDevice()) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_TICKETS");
            }
            String customer = name == null || name.isBlank() ? null : name.trim();
            Ticket created = new Ticket(q, q.nextNumber(), customer);
            created.setCustomerEmail(email == null || email.isBlank() ? null : email.trim());
            created.setPublicKeys(PublicTokens.hash(token), deviceHash);
            Ticket ticket = tickets.save(created);
            // write while this organization's context is in force (row-level security), not at commit
            tickets.flush();
            return view(ticket, token, false);
        });
    }

    // ---------------------------------------------------------------- the ticket (tracking token)

    @Transactional(readOnly = true)
    public PublicTicketView ticket(String token, String clientIp) {
        read(clientIp);
        Ticket found = byToken(token);
        boolean readOnly = !standingOrUnknown(found.getOrganizationId(), found.getSiteId()).acceptsNewWork();
        return tenants.as(inside(found.getOrganizationId(), found.getSiteId()), "",
                () -> view(tickets.findById(found.getId()).orElseThrow(PublicQueueService::notFound), null, readOnly));
    }

    /** Existing tickets of an organization that cannot work are read-only: no cancellation either. */
    public PublicTicketView cancel(String token, String clientIp) {
        read(clientIp);
        Ticket found = byToken(token);
        if (!standingOrUnknown(found.getOrganizationId(), found.getSiteId()).acceptsNewWork()) {
            throw unavailable();
        }
        return tenants.as(inside(found.getOrganizationId(), found.getSiteId()), "", () -> {
            Ticket ticket = tickets.findById(found.getId()).orElseThrow(PublicQueueService::notFound);
            try {
                ticket.cancel();
            } catch (TicketTransitionException e) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "INVALID_TRANSITION");
            }
            tickets.flush();
            return view(ticket, null, false);
        });
    }

    // ---------------------------------------------------------------- for appointment-service (/internal)

    /** The queue behind a public code, for public booking: where it is, its pace and its weekly hours. */
    public record QueueForBooking(String organizationId, String siteId, Long queueId, String queueName, int avgServiceMinutes,
                                  List<Hours> hours) {
        public record Hours(int dayOfWeek, LocalTime opensAt, LocalTime closesAt) {
        }
    }

    @Transactional(readOnly = true)
    public QueueForBooking forBooking(String code) {
        ServiceQueue q = byCode(code);
        List<QueueForBooking.Hours> week = tenants.as(inside(q.getOrganizationId(), q.getSiteId()), "",
                () -> hours.findBySiteIdOrderByDayOfWeekAscOpensAtAsc(q.getSiteId()).stream()
                        .map(h -> new QueueForBooking.Hours(h.getDayOfWeek(), h.getOpensAt(), h.getClosesAt())).toList());
        return new QueueForBooking(q.getOrganizationId(), q.getSiteId(), q.getId(), q.getName(), q.getAvgServiceMinutes(), week);
    }

    // ---------------------------------------------------------------- helpers

    private void read(String clientIp) {
        if (!limits.tryAcquire("read-ip:" + clientIp, config.readsPerIpPerMinute(), Duration.ofMinutes(1))) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED");
        }
    }

    /** The site's public card, or null when the organization cannot take customers now (or the platform does not answer). */
    private PublicSiteCard cardIfAvailable(ServiceQueue q) {
        try {
            if (!standing.standing(q.getOrganizationId(), q.getSiteId()).acceptsNewWork()) {
                return null;
            }
            return card(q.getOrganizationId(), q.getSiteId());
        } catch (OrganizationStanding.StandingUnavailableException e) {
            return null;
        }
    }

    /** A site's card changes rarely: kept one minute (the status is never cached). */
    private PublicSiteCard card(String organizationId, String siteId) {
        long now = clock.millis();
        CachedCard cached = cardCache.get(siteId);
        if (cached != null && cached.until() > now) {
            return cached.card();
        }
        PublicSiteCard card = cards.card(organizationId, siteId);
        cardCache.put(siteId, new CachedCard(card, now + 60_000));
        return card;
    }

    private OrganizationStanding standingOrUnknown(String organizationId, String siteId) {
        try {
            return standing.standing(organizationId, siteId);
        } catch (OrganizationStanding.StandingUnavailableException e) {
            return OrganizationStanding.UNKNOWN;
        }
    }

    private ServiceQueue byCode(String code) {
        if (code == null || code.isBlank() || code.length() > 32) {
            throw notFound();
        }
        return tenants.as(CUSTOMER, code, () -> queues.findByPublicCode(code).orElseThrow(PublicQueueService::notFound));
    }

    private Ticket byToken(String token) {
        if (!PublicTokens.wellFormed(token)) {
            throw notFound();
        }
        String hash = PublicTokens.hash(token);
        return tenants.as(CUSTOMER, hash, () -> tickets.findByTrackingHash(hash).orElseThrow(PublicQueueService::notFound));
    }

    private PublicTicketView view(Ticket t, String token, boolean readOnly) {
        ServiceQueue q = t.getQueue();
        long position = t.getStatus() == TicketStatus.WAITING
                ? tickets.countByQueueIdAndStatusAndNumberLessThan(q.getId(), TicketStatus.WAITING, t.getNumber()) + 1 : 0;
        PublicSiteCard card;
        try {
            card = card(q.getOrganizationId(), q.getSiteId());
        } catch (OrganizationStanding.StandingUnavailableException e) {
            card = null;
        }
        return new PublicTicketView(token, t.getCode(), t.getStatus(), q.getName(), q.getPublicCode(), q.getCounter(), position,
                position * q.getAvgServiceMinutes(), t.getCreatedAt(), t.getCalledAt(), readOnly,
                card == null ? null : card.organizationType(), card == null ? null : card.siteName(), card == null ? null : card.shortName(),
                card == null ? null : card.color(), card == null ? null : card.tint());
    }

    /** The one answer a customer gets when the organization cannot take them: no reason given. */
    static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "UNAVAILABLE");
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "NOT_FOUND");
    }
}
