package ma.ensa.queueservice.domain;

import ma.ensa.queueservice.web.InternalBookingQueueController.Arrival;
import ma.ensa.queueservice.web.Views.BookingQueue;
import ma.ensa.queueservice.web.Views.PublicQueueView;
import ma.ensa.queueservice.web.Views.WeeklyHoursView;
import ma.ensa.queueservice.web.Views.PublicTicketView;
import ma.ensa.tiko.context.OrganizationStanding;
import ma.ensa.tiko.context.WaitEstimateRequest;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantDatabase;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The customer's side (no account): a queue reached by its QR code, a ticket followed by its id.
 * <p>
 * Every ticket creation asks platform-service for the organization's REAL status at that moment,
 * whatever any token says. An organization that is SUSPENDED, CANCELLED or not yet paid, or a
 * site kept read-only after a downgrade, takes no new ticket, and existing tickets become
 * read-only (they can be followed, not cancelled). The customer gets the same neutral answer,
 * UNAVAILABLE, whatever the reason: it never mentions billing. If the platform cannot answer,
 * nothing is created (fail closed).
 */
@Service
@Transactional
public class PublicQueueService {

    /** No caller: only the row matching the secret being looked up is visible (policy public_lookup). */
    static final TenantContext CUSTOMER = new TenantContext("customer", "", "", "", "CUSTOMER", List.of(), false);

    private final ServiceQueueRepository queues;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final TicketRepository tickets;
    private final WeeklyHoursRepository hours;
    private final CheckInProof checkInProof;
    private final WaitEstimationClient estimates;
    private final OrganizationQueuePolicies policies;
    private final TenantDatabase tenants;
    private final OrganizationStanding.Source standing;

    public PublicQueueService(ServiceQueueRepository queues, TicketRepository tickets, WeeklyHoursRepository hours, CheckInProof checkInProof, WaitEstimationClient estimates, OrganizationQueuePolicies policies, TenantDatabase tenants, OrganizationStanding.Source standing, org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.queues = queues;
        this.tickets = tickets;
        this.hours = hours;
        this.checkInProof = checkInProof;
        this.estimates = estimates;
        this.policies = policies;
        this.tenants = tenants;
        this.standing = standing;
        this.jdbc = jdbc;
    }

    /** The organization and site of one queue, as the customer's ticket is written: that site only. */
    static TenantContext inside(String organizationId, String siteId) {
        return new TenantContext("customer", "", organizationId, "", "CUSTOMER", List.of(siteId), false);
    }

    @Transactional(readOnly = true)
    public PublicQueueView queue(String code) {
        ServiceQueue q = byCode(code);
        var policy = policies.forQueue(q);
        boolean available = q.isPublished(policy) && acceptsNewWork(q.getOrganizationId(), q.getSiteId());
        return tenants.as(inside(q.getOrganizationId(), q.getSiteId()), "", () -> {
            long waiting = tickets.countByQueueIdAndStatus(q.getId(), TicketStatus.WAITING);
            return new PublicQueueView(code, available, policy.nameOr(q.getName()),
                    available && policy.walkInEnabled() && q.isOpen(), waiting, estimate(q, waiting, policy),
                    available && policy.appointmentEnabled(), policy.name() != null, policy.color());
        });
    }

    @Transactional(readOnly = true)
    public BookingQueue bookingQueue(String code) {
        ServiceQueue queue = byCode(code);
        var policy = policies.forQueue(queue);
        if (!queue.isPublished(policy) || !policy.appointmentEnabled() || !acceptsNewWork(queue.getOrganizationId(), queue.getSiteId())) {
            throw unavailable();
        }
        return tenants.as(inside(queue.getOrganizationId(), queue.getSiteId()), "", () -> {
            var intervals = hours.findBySiteIdOrderByDayOfWeekAscOpensAtAsc(queue.getSiteId()).stream()
                    .map(h -> new WeeklyHoursView(h.getDayOfWeek(), h.getOpensAt().toString(), h.getClosesAt().toString()))
                    .toList();
            return new BookingQueue(queue.getId(), queue.getOrganizationId(), queue.getSiteId(), policy.nameOr(queue.getName()),
                    BookingCalendar.effectiveHours(intervals, queue.hasBookingSchedule(), policy), policy.durationMinutes(), policy.color(),
                    capacity(queue.getOrganizationId()));
        });
    }

    private List<ma.ensa.queueservice.web.Views.CapacityStation> capacity(String organization) {
        return policies.capacity(organization).stream().map(row -> new ma.ensa.queueservice.web.Views.CapacityStation(
                row.id(), row.active() && !row.maintenance() ? row.queueIds() : List.of(), row.opensAt(), row.closesAt())).toList();
    }

    @Transactional(readOnly = true)
    public BookingQueue staffBookingQueue(long id, String organization, String site) {
        String code = tenants.as(inside(organization, site), "", () ->
                queues.findById(id).map(ServiceQueue::getPublicCode).orElseThrow(PublicQueueService::notFound));
        return bookingQueue(code);
    }

    public UUID takeForAppointment(Arrival request) {
        return tenants.as(inside(request.organizationId(), request.siteId()), "", () -> {
            ServiceQueue queue = queues.findByIdForUpdate(request.queueId()).orElseThrow(PublicQueueService::notFound);
            var existing = tickets.findByAppointmentId(request.appointmentId());
            if (existing.isPresent()) return existing.get().getId();
            if ((request.operatorSubject() == null || request.operatorSubject().isBlank()) &&
                    !checkInProof.valid(queue.getOrganizationId(), queue.getId(), request.proof(), Instant.now())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "INVALID_CHECK_IN_CODE");
            }
            if (!queue.isOpen()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "QUEUE_CLOSED");
            }
            if (!acceptsNewWork(queue.getOrganizationId(), queue.getSiteId())) throw unavailable();
            var policy = policies.forQueue(queue);
            Ticket ticket = new Ticket(queue, queue.nextNumber(), request.name(),
                    policy.prefix() == null ? queue.getPrefix() : policy.prefix());
            ticket.setCustomerEmail(request.email());
            ticket.linkAppointment(request.appointmentId());
            // a citizen's booking becomes the citizen's ticket: "Mon espace" follows it like a walk-in
            if (request.ownerSubject() != null && !request.ownerSubject().isBlank()) ticket.assignCitizen(request.ownerSubject());
            UUID id = tickets.saveAndFlush(ticket).getId();
            if (request.operatorSubject() != null && !request.operatorSubject().isBlank()) {
                jdbc.update("INSERT INTO assisted_arrival_audit (organization_id, actor, ticket_id) VALUES (?,?,?)",
                        queue.getOrganizationId(), request.operatorSubject(), id);
            }
            return id;
        });
    }

    public record QueueReference(Long id, String organizationId) {}

    @Transactional(readOnly = true)
    public QueueReference queueReference(String code) {
        var queue = byCode(code);
        return new QueueReference(queue.getId(), queue.getOrganizationId());
    }

    public record CatalogEntry(String code, String name, boolean open, boolean appointmentEnabled) {}

    @Transactional(readOnly = true)
    public List<CatalogEntry> catalog(String organizationId) {
        var catalog = new TenantContext("", "", organizationId, "", "PUBLIC_CATALOG", List.of(), false);
        var entries = tenants.as(catalog, "", () -> queues.findByOrganizationIdOrderByNameAscIdAsc(organizationId));
        var siteAccess = new java.util.HashMap<String, Boolean>();
        return entries.stream()
                .filter(queue -> siteAccess.computeIfAbsent(queue.getSiteId(), site -> acceptsNewWork(organizationId, site)))
                .flatMap(queue -> {
                    var policy = policies.forQueue(queue);
                    if (!queue.isPublished(policy)) return java.util.stream.Stream.empty();
                    return java.util.stream.Stream.of(new CatalogEntry(queue.getPublicCode(), policy.nameOr(queue.getName()),
                            queue.isOpen() && policy.walkInEnabled(), policy.appointmentEnabled()));
                })
                .toList();
    }

    public PublicTicketView take(String code, String name) {
        return take(code, name, null);
    }

    public PublicTicketView take(String code, String name, String email) {
        return take(code, name, email, null);
    }

    public PublicTicketView take(String code, String name, String email, String proof) {
        return take(code, name, email, proof, null);
    }

    public PublicTicketView take(String code, String name, String email, String proof, UUID requestId) {
        return admit(code, name, email, proof, requestId, null, null);
    }

    public PublicTicketView assisted(String code, String name, UUID requestId) {
        var caller = ma.ensa.tiko.context.TenantContextHolder.require().requireRole(TenantContext.ORG_ADMIN, TenantContext.MANAGER);
        if (TenantContext.SUPPORT.equals(caller.role())) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "FORBIDDEN");
        return admit(code, name, null, null, requestId, caller, null);
    }

    public PublicTicketView citizenArrival(String code, String name, String proof, UUID requestId) {
        var citizen=ma.ensa.tiko.context.TenantContextHolder.require().requireCitizen();
        return admit(code, name, citizen.email(), proof, requestId, null, citizen);
    }

    @Transactional(readOnly = true)
    public List<OwnedTicket> citizenTickets() {
        var citizen=ma.ensa.tiko.context.TenantContextHolder.require().requireCitizen();
        return tickets.findTop100ByOwnerSubjectOrderByCreatedAtDesc(citizen.subject()).stream()
                .map(ticket -> new OwnedTicket(ticket.getId(),ticket.getCode(),ticket.getStatus(),ticket.getCreatedAt())).toList();
    }

    public record OwnedTicket(UUID id, String code, TicketStatus status, Instant createdAt) {}

    private PublicTicketView admit(String code, String name, String email, String proof, UUID requestId, TenantContext operator, TenantContext citizen) {
        ServiceQueue found = byCode(code);
        if (citizen != null && citizen.hasOrganization() && !citizen.organizationId().equals(found.getOrganizationId())) throw notFound();
        if (operator != null && (!operator.organizationId().equals(found.getOrganizationId()) || !operator.siteIds().contains(found.getSiteId()))) {
            throw notFound();
        }
        var policy = policies.forQueue(found);
        if (!found.isPublished(policy) || !policy.walkInEnabled() || !acceptsNewWork(found.getOrganizationId(), found.getSiteId())) {
            throw unavailable();
        }
        if (operator == null && policy.name() != null && (proof == null || !proof.startsWith("o.")
                || !checkInProof.valid(found.getOrganizationId(), found.getId(), proof, Instant.now()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "INVALID_CHECK_IN_CODE");
        }
        return tenants.as(inside(found.getOrganizationId(), found.getSiteId()), "", () -> {
            ServiceQueue q = queues.findByIdForUpdate(found.getId()).orElseThrow(PublicQueueService::notFound);
            if (!q.isOpen()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "QUEUE_CLOSED");
            }
            if (requestId != null) {
                var existing = tickets.findByQueueIdAndWalkInRequestId(q.getId(), requestId);
                if (existing.isPresent()) return view(existing.get(), false);
            }
            String customer = name == null || name.isBlank() ? null : name.trim();
            Ticket created = new Ticket(q, q.nextNumber(), customer, policy.prefix() == null ? q.getPrefix() : policy.prefix());
            created.identifyWalkIn(requestId);
            if (citizen != null) created.assignCitizen(citizen.subject());
            created.setCustomerEmail(email == null || email.isBlank() ? null : email.trim());
            Ticket ticket = tickets.save(created);
            // write while this organization's context is in force (row-level security), not at commit
            tickets.flush();
            if (operator != null) {
                jdbc.update("INSERT INTO assisted_arrival_audit (organization_id, actor, ticket_id) VALUES (?,?,?)",
                        q.getOrganizationId(), operator.subject(), ticket.getId());
            }
            return view(ticket, false);
        });
    }

    @Transactional(readOnly = true)
    public StreamScope streamScope(UUID id) {
        var ticket = byId(id);
        return new StreamScope(ticket.getOrganizationId(), ticket.getQueue().getId());
    }

    public record StreamScope(String organizationId, Long queueId) {}

    @Transactional(readOnly = true)
    public PublicTicketView ticket(UUID id) {
        Ticket found = byId(id);
        boolean readOnly = !standingOrUnknown(found.getOrganizationId(), found.getSiteId()).acceptsNewWork();
        return tenants.as(inside(found.getOrganizationId(), found.getSiteId()), "", () -> view(tickets.findById(id).orElseThrow(PublicQueueService::notFound), readOnly));
    }

    /** Existing tickets of an organization that cannot work are read-only: no cancellation either. */
    public PublicTicketView cancel(UUID id) {
        TicketRepository.TicketLocation found = location(id);
        if (!acceptsNewWork(found.getOrganizationId(), found.getSiteId())) {
            throw unavailable();
        }
        return tenants.as(inside(found.getOrganizationId(), found.getSiteId()), "", () -> {
            Ticket ticket = tickets.findByIdForUpdate(id).orElseThrow(PublicQueueService::notFound);
            ticket.cancel();
            tickets.flush();
            return view(ticket, false);
        });
    }

    public PublicTicketView confirmDeparture(UUID id) {
        TicketRepository.TicketLocation found = location(id);
        if (!acceptsNewWork(found.getOrganizationId(), found.getSiteId())) {
            throw unavailable();
        }
        return tenants.as(inside(found.getOrganizationId(), found.getSiteId()), "", () -> {
            Ticket ticket = tickets.findByIdForUpdate(id).orElseThrow(PublicQueueService::notFound);
            ticket.confirmDeparture();
            tickets.flush();
            return view(ticket, false);
        });
    }

    // ---------------------------------------------------------------- helpers

    private boolean acceptsNewWork(String organizationId, String siteId) {
        try {
            return standing.standing(organizationId, siteId).acceptsNewWork();
        } catch (OrganizationStanding.StandingUnavailableException e) {
            return false;
        }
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

    private TicketRepository.TicketLocation location(UUID id) {
        return tenants.as(CUSTOMER, id.toString(), () -> tickets.findLocationById(id)
                .orElseThrow(PublicQueueService::notFound));
    }

    private Ticket byId(UUID id) {
        return tenants.as(CUSTOMER, id.toString(), () -> tickets.findById(id).orElseThrow(PublicQueueService::notFound));
    }

    private PublicTicketView view(Ticket t, boolean readOnly) {
        ServiceQueue q = t.getQueue();
        boolean waiting = t.getStatus() == TicketStatus.WAITING;
        long position = waiting ? tickets.countAhead(q.getId(), t.getId(), prioritySeconds) + 1 : 0;
        ma.ensa.tiko.context.QueueServicePolicy policy = null;
        try {
            if (waiting) policy = policies.forQueue(q);
        } catch (ResponseStatusException ignored) {
            // The customer's ticket remains viewable when the organization service is offline.
        }
        Long minutes = policy != null ? estimate(q, position - 1, policy) : null;
        return new PublicTicketView(t.getId(), t.getCode(), t.getStatus(), policy == null ? q.getName() : policy.nameOr(q.getName()),
                waiting ? null : t.getCounterName(), position, minutes, t.getCreatedAt(), t.getCalledAt(), readOnly,
                t.getDepartedAt(), t.getCallExpiresAt(), minutes == null ? null : Instant.now());
    }

    @org.springframework.beans.factory.annotation.Value("${tiko.queue.appointment-priority-seconds:300}")
    private long prioritySeconds;

    private Long estimate(ServiceQueue queue, long ahead, ma.ensa.tiko.context.QueueServicePolicy policy) {
        int averageMinutes = policy.durationMinutes() == null ? queue.getAvgServiceMinutes() : policy.durationMinutes();
        long stations = 1;
        long sharedMinutes = 0;
        if (policy.configuredCounters()) {
            var now = java.time.LocalTime.now(java.time.ZoneId.of("Africa/Casablanca"));
            if (!queue.isOpen() || (policy.opensAt() != null && (now.isBefore(java.time.LocalTime.parse(policy.opensAt()))
                    || !now.isBefore(java.time.LocalTime.parse(policy.closesAt()))))) return null;
            var ids = policy.stations().stream().filter(row -> row.active() && !row.maintenance())
                    .map(row -> row.id().toString()).collect(java.util.stream.Collectors.joining(","));
            record Forecast(long stations, long sharedMinutes) {}
            var load = jdbc.queryForObject("""
                    WITH compatible AS (
                        SELECT counter_id, queue_ids FROM agent_desk WHERE organization_id=? AND NOT paused
                          AND expires_at > now() AND ? = ANY(queue_ids)
                          AND counter_id = ANY(string_to_array(?, ',')::uuid[])
                    ), competing AS (
                        SELECT DISTINCT unnest(queue_ids) AS id FROM compatible
                    )
                    SELECT (SELECT count(*) FROM compatible),
                           coalesce(sum(q.avg_service_minutes),0)
                    FROM ticket t JOIN service_queue q ON q.id=t.queue_id
                    WHERE t.status IN ('WAITING','CALLED','IN_SERVICE') AND q.id<>?
                      AND (q.id IN (SELECT id FROM competing) OR t.assigned_counter_id IN (SELECT counter_id FROM compatible))
                    """, (rs, row) -> new Forecast(rs.getLong(1), rs.getLong(2)),
                    queue.getOrganizationId(), queue.getId(), ids, queue.getId());
            if (load == null || load.stations() == 0) return null;
            stations = load.stations();
            sharedMinutes = load.sharedMinutes();
        }
        Instant calledAt = tickets.findByQueueIdAndStatusInOrderByNumberAsc(queue.getId(), QueueService.OCCUPIED).stream()
                .findFirst().map(ticket -> ticket.getServiceStartedAt() == null ? ticket.getCalledAt() : ticket.getServiceStartedAt())
                .orElse(null);
        long ownMinutes = estimates.estimate(new WaitEstimateRequest(ahead, averageMinutes, calledAt, Instant.now()));
        return (long) Math.ceil((ownMinutes + sharedMinutes) / (double) stations);
    }

    /** The one answer a customer gets when the organization cannot take them: no reason given. */
    static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "UNAVAILABLE");
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "NOT_FOUND");
    }
}
