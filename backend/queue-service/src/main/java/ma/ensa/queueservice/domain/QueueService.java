package ma.ensa.queueservice.domain;

import ma.ensa.queueservice.web.Views.CounterView;
import ma.ensa.queueservice.web.Views.QueueCreateRequest;
import ma.ensa.queueservice.web.Views.QueueRequest;
import ma.ensa.queueservice.web.Views.QueueView;
import ma.ensa.queueservice.web.Views.ScheduleRequest;
import ma.ensa.queueservice.web.Views.TicketView;
import ma.ensa.queueservice.web.Views.WeeklyHoursRequest;
import ma.ensa.queueservice.web.Views.WeeklyHoursView;
import ma.ensa.tiko.context.OrganizationEmailNotice;
import ma.ensa.tiko.context.QueueServicePolicy;
import ma.ensa.tiko.context.TenantAccessException;
import ma.ensa.tiko.context.TenantDatabase;
import org.springframework.context.ApplicationEventPublisher;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalTime;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import static ma.ensa.tiko.context.TenantContext.AGENT;
import static ma.ensa.tiko.context.TenantContext.MANAGER;
import static ma.ensa.tiko.context.TenantContext.ORG_ADMIN;

/**
 * Queues, the counter and the weekly hours of a site, for the staff of an organization.
 * <p>
 * Isolation is NOT checked here: every query is filtered by PostgreSQL row-level security with
 * the caller's organization and sites (see V3 and tiko-context). A queue or ticket of another
 * organization, or of a site the caller is not assigned to, simply does not exist for this code
 * (404). Only the caller's role is checked here.
 */
@Service
@Transactional
public class QueueService {
    static final List<TicketStatus> OCCUPIED = List.of(TicketStatus.CALLED, TicketStatus.IN_SERVICE);

    private final EstablishmentRepository sites;
    private final ServiceQueueRepository queues;
    private final TicketRepository tickets;
    private final WeeklyHoursRepository hours;
    private final CheckInProof checkInProof;
    private final ApplicationEventPublisher events;
    private final OrganizationQueuePolicies policies;
    private final TenantDatabase tenants;
    // after the line moved: "bientôt votre tour" (QueueFeatures depends on this class, hence the provider)
    private final org.springframework.beans.factory.ObjectProvider<QueueFeatures> soon;

    public QueueService(EstablishmentRepository sites, ServiceQueueRepository queues,
                        TicketRepository tickets, WeeklyHoursRepository hours, CheckInProof checkInProof, ApplicationEventPublisher events,
                        org.springframework.beans.factory.ObjectProvider<QueueFeatures> soon, OrganizationQueuePolicies policies, TenantDatabase tenants) {
        this.sites = sites;
        this.queues = queues;
        this.tickets = tickets;
        this.hours = hours;
        this.checkInProof = checkInProof;
        this.events = events;
        this.soon = soon;
        this.policies = policies;
        this.tenants = tenants;
    }

    private static TenantContext staff() {
        return TenantContextHolder.require().requireRole(AGENT, MANAGER, ORG_ADMIN);
    }

    private static TenantContext manager() {
        return TenantContextHolder.require().requireRole(MANAGER, ORG_ADMIN);
    }

    // ---------------------------------------------------------------- queues

    @Transactional(readOnly = true)
    public List<QueueView> queues(String siteId) {
        staff();
        return queues.findBySiteIdOrderByIdAsc(siteId).stream().map(this::toView).toList();
    }

    public QueueView createQueue(QueueCreateRequest request) {
        TenantContext caller = manager();
        Establishment site = site(caller, request.siteId());
        ServiceQueue queue = new ServiceQueue(site, request.name(), request.prefix(), request.avgServiceMinutes(), request.counter());
        return toView(queues.save(queue));
    }

    public QueueView provisionServiceQueue(UUID organization, UUID siteId, UUID serviceId, String name, String prefix, int duration) {
        var scope = new TenantContext("organization-service", "", organization.toString(), "", ORG_ADMIN, List.of(siteId.toString()), false);
        return tenants.as(scope, "", () -> {
            var existing = queues.findByOrganizationIdAndServiceDefinitionId(scope.organizationId(), serviceId);
            if (existing.isPresent()) return toView(existing.get());
            var queue = new ServiceQueue(site(scope, siteId.toString()), name, prefix, duration, "—");
            queue.linkServiceDefinition(serviceId);
            return toView(queues.save(queue));
        });
    }

    public QueueView updateQueue(Long queueId, QueueRequest request) {
        manager();
        ServiceQueue queue = lockedQueue(queueId);
        queue.update(request.name(), request.prefix(), request.avgServiceMinutes(), request.counter());
        return toView(queue);
    }

    /** A queue that already handed out tickets is history: it can be closed, not deleted. */
    public void deleteQueue(Long queueId) {
        manager();
        ServiceQueue queue = lockedQueue(queueId);
        if (policies.forQueue(queue).name() != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "QUEUE_LINKED_SERVICE");
        }
        if (tickets.existsByQueueId(queueId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "QUEUE_HAS_TICKETS");
        }
        queues.delete(queue);
    }

    // ---------------------------------------------------------------- counter

    @Transactional(readOnly = true)
    public CounterView counter(Long queueId) { return counter(queueId, null); }

    @Transactional(readOnly = true)
    public CounterView counter(Long queueId, UUID counterId) {
        var caller = staff();
        var queue = queues.findById(queueId).orElseThrow(QueueService::notFound);
        if (AGENT.equals(caller.role()) && (counterId != null || policies.forQueue(queue).configuredCounters())) {
            throw new TenantAccessException(403, "FORBIDDEN");
        }
        return counterView(queue, counterId);
    }

    @Transactional(readOnly = true)
    public String checkInCode(Long id) {
        manager();
        ServiceQueue queue = queues.findById(id).orElseThrow(QueueService::notFound);
        return checkInProof.issue(queue.getId(), java.time.Instant.now());
    }

    @Transactional(readOnly = true)
    public List<ma.ensa.queueservice.web.Views.OccupiedCounter> occupiedCounters() {
        manager();
        return tickets.findByStatusIn(OCCUPIED).stream()
                .map(ticket -> new ma.ensa.queueservice.web.Views.OccupiedCounter(ticket.getQueue().getId(), ticket.getAssignedCounterId(), ticket.getQueue().getName(), ticket.getCode(), ticket.getStatus(), ticket.getCalledAt(), ticket.getServiceStartedAt()))
                .toList();
    }

    /** Calls the next waiting ticket when the counter is free. */
    public CounterView callNext(Long queueId, UUID counterId) {
        staff();
        ServiceQueue queue = lockedQueue(queueId);
        var policy = policies.forQueue(queue);
        if (counterId != null || policy.configuredCounters()) {
            throw new TenantAccessException(403, "FORBIDDEN");
        }
        if (!queue.isOpen()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "QUEUE_CLOSED");
        }
        if (!queue.isPublished(policy)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "COUNTER_UNAVAILABLE");
        }
        if (tickets.findByQueueIdAndStatusInOrderByNumberAsc(queueId, OCCUPIED).stream()
                .anyMatch(ticket -> java.util.Objects.equals(ticket.getAssignedCounterId(), counterId)
                        || ticket.getAssignedCounterId() == null)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "COUNTER_OCCUPIED");
        }
        callWaitingTicket(queue, null);
        return counterView(queue, counterId);
    }

    private static QueueServicePolicy.Station availableStation(QueueServicePolicy policy, UUID counterId) {
        return policy.stations().stream()
                .filter(station -> station.id().equals(counterId) && station.active() && !station.maintenance())
                .findFirst().orElse(null);
    }

    private void callWaitingTicket(ServiceQueue queue, QueueServicePolicy.Station station) {
        tickets.findFirstForUpdateByQueueIdAndStatusOrderByNumberAsc(queue.getId(), TicketStatus.WAITING)
                .ifPresent(ticket -> {
                    ticket.call(station == null ? null : station.id(), station == null ? null : station.name());
                    notifyCustomer(ticket, "C'est votre tour",
                            "Présentez le ticket " + ticket.getCode() + " au guichet " + ticket.getCounterName() + ".");
                });
        tickets.flush();
        soon.ifAvailable(features -> features.notifySoon(queue));
    }

    public CounterView setOpen(Long queueId, boolean open) {
        manager();
        ServiceQueue queue = lockedQueue(queueId);
        queue.setOpen(open);
        return counterView(queue);
    }

    private static String servicingAgent() {
        TenantContext caller = TenantContextHolder.require().requireRole(AGENT);
        if (!AGENT.equals(caller.role()) || caller.subject().isBlank()) {
            throw new TenantAccessException(403, "FORBIDDEN");
        }
        return caller.subject();
    }

    public CounterView startService(UUID ticketId) {
        String agent = servicingAgent();
        Ticket ticket = tickets.findByIdForUpdate(ticketId).orElseThrow(QueueService::notFound);
        if (!ticket.canBeStartedBy(agent)) throw new TenantAccessException(403, "FORBIDDEN");
        if (ticket.callExpired(java.time.Instant.now())) throw new ResponseStatusException(HttpStatus.CONFLICT, "COUNTER_UNAVAILABLE");
        ticket.startService(agent);
        return counterView(ticket.getQueue(), ticket.getAssignedCounterId());
    }

    public CounterView serve(UUID ticketId) {
        String agent = servicingAgent();
        Long queueId = tickets.findQueueId(ticketId).orElseThrow(QueueService::notFound);
        ServiceQueue queue = lockedQueue(queueId);
        Ticket ticket = tickets.findByIdForUpdate(ticketId).orElseThrow(QueueService::notFound);
        if (!queueId.equals(ticket.getQueue().getId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "TICKET_MOVED");
        }
        if (!ticket.canBeCompletedBy(agent)) {
            throw new TenantAccessException(403, "FORBIDDEN");
        }
        ticket.serve();
        notifyCustomer(ticket, "Prestation terminée", "La prestation du ticket " + ticket.getCode() + " est terminée.");
        if (queue.isOpen() && ticket.getCallExpiresAt() == null && ticket.getAssignedCounterId() == null) {
            nextAfterService(queue, ticket);
        }
        return counterView(queue, ticket.getAssignedCounterId());
    }

    private void nextAfterService(ServiceQueue queue, Ticket ticket) {
        QueueServicePolicy policy;
        try {
            policy = policies.forQueue(queue);
        } catch (ResponseStatusException unavailable) {
            if (unavailable.getStatusCode() == HttpStatus.SERVICE_UNAVAILABLE) return;
            throw unavailable;
        }
        var station = availableStation(policy, ticket.getAssignedCounterId());
        if (queue.isPublished(policy) && (station != null || (ticket.getAssignedCounterId() == null && !policy.configuredCounters()))) {
            tickets.flush();
            callWaitingTicket(queue, station);
        }
    }

    public CounterView noShow(UUID ticketId) {
        String agent = servicingAgent();
        Ticket ticket = tickets.findByIdForUpdate(ticketId).orElseThrow(QueueService::notFound);
        if (!ticket.canBeStartedBy(agent)) throw new TenantAccessException(403, "FORBIDDEN");
        ticket.noShow();
        return counterView(ticket.getQueue(), ticket.getAssignedCounterId());
    }

    void notifyCustomer(Ticket ticket, String subject, String body) {
        if (ticket.getCustomerEmail() == null) return;
        events.publishEvent(new OrganizationEmailNotice(ticket.getOrganizationId(), ticket.getCustomerEmail(), subject, body));
    }

    // ---------------------------------------------------------------- weekly hours of a site

    @Transactional(readOnly = true)
    public List<WeeklyHoursView> schedule(String siteId) {
        staff();
        var intervals = hours.findBySiteIdOrderByDayOfWeekAscOpensAtAsc(siteId).stream().map(QueueService::toView).toList();
        if (!intervals.isEmpty() || sites.findById(siteId).map(Establishment::hasBookingSchedule).orElse(false)) {
            return intervals;
        }
        return queues.findBySiteIdOrderByIdAsc(siteId).stream().findFirst()
                .map(policies::forQueue)
                .map(policy -> BookingCalendar.effectiveHours(intervals, false, policy)).orElse(intervals);
    }

    /**
     * Replaces the whole calendar. Intervals are ordered before checking, so an overlap is the
     * only way two intervals of one day can collide; the database re-checks the range itself.
     */
    public List<WeeklyHoursView> replaceSchedule(String siteId, ScheduleRequest request) {
        TenantContext caller = manager();
        Establishment site = site(caller, siteId);
        var intervals = request.intervals().stream()
                .sorted(Comparator.comparing(WeeklyHoursRequest::dayOfWeek).thenComparing(WeeklyHoursRequest::opensAt))
                .toList();
        int previousDay = -1;
        LocalTime previousClose = null;
        for (WeeklyHoursRequest interval : intervals) {
            LocalTime opensAt = LocalTime.parse(interval.opensAt());
            LocalTime closesAt = LocalTime.parse(interval.closesAt());
            if (!opensAt.isBefore(closesAt) || (interval.dayOfWeek() == previousDay && opensAt.isBefore(previousClose))) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID");
            }
            previousDay = interval.dayOfWeek();
            previousClose = closesAt;
        }
        site.markBookingScheduleConfigured();
        hours.deleteBySiteId(siteId);
        return hours.saveAll(intervals.stream()
                        .map(i -> new WeeklyHours(site, i.dayOfWeek().shortValue(), LocalTime.parse(i.opensAt()), LocalTime.parse(i.closesAt())))
                        .toList())
                .stream().map(QueueService::toView).toList();
    }

    // ---------------------------------------------------------------- helpers

    /**
     * The anchor of a site, created on first use for the caller's organization. If the site is not
     * one of the caller's sites, row-level security refuses the insert, or hides the existing row.
     */
    private Establishment site(TenantContext caller, String siteId) {
        sites.createIfMissing(caller.organizationId(), siteId);
        return sites.findById(siteId).orElseThrow(() -> new TenantAccessException(403, "FORBIDDEN"));
    }

    private ServiceQueue lockedQueue(Long id) {
        return queues.findByIdForUpdate(id).orElseThrow(QueueService::notFound);
    }

    private static ResponseStatusException notFound() {
        // the same answer for "does not exist" and "belongs to someone else": ids are not to be probed
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "NOT_FOUND");
    }

    CounterView counterAfterTransfer(ServiceQueue queue) { return counterView(queue); }

    private CounterView counterView(ServiceQueue queue) {
        return counterView(queue, null);
    }

    private CounterView counterView(ServiceQueue queue, UUID counterId) {
        List<Ticket> called = tickets.findByQueueIdAndStatusInOrderByNumberAsc(queue.getId(), OCCUPIED).stream()
                .filter(ticket -> java.util.Objects.equals(ticket.getAssignedCounterId(), counterId)).toList();
        TicketView current = called.isEmpty() ? null : toView(called.get(called.size() - 1));
        List<TicketView> waiting = tickets.findByQueueIdAndStatusOrderByNumberAsc(queue.getId(), TicketStatus.WAITING)
                .stream().map(this::toView).toList();
        return new CounterView(toView(queue), current, waiting);
    }

    QueueView toView(ServiceQueue q) {
        long waiting = tickets.countByQueueIdAndStatus(q.getId(), TicketStatus.WAITING);
        return new QueueView(q.getId(), q.getSiteId(), q.getName(), q.getPrefix(), q.getCounter(), q.getAvgServiceMinutes(),
                waiting, waiting * q.getAvgServiceMinutes(), q.isOpen(), q.getPublicCode());
    }

    private TicketView toView(Ticket t) {
        ServiceQueue q = t.getQueue();
        long position = t.getStatus() == TicketStatus.WAITING
                ? tickets.countByQueueIdAndStatusAndNumberLessThan(q.getId(), TicketStatus.WAITING, t.getNumber()) + 1
                : 0;
        return new TicketView(t.getId(), t.getCode(), t.getStatus(), q.getId(), q.getName(), t.getCounterName(),
                t.getOwnerName(), position, position * q.getAvgServiceMinutes(), t.getCreatedAt(), t.getCalledAt());
    }

    private static WeeklyHoursView toView(WeeklyHours interval) {
        return new WeeklyHoursView(interval.getDayOfWeek(), interval.getOpensAt().toString(), interval.getClosesAt().toString());
    }
}
