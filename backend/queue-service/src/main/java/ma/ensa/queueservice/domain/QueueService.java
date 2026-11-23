package ma.ensa.queueservice.domain;

import ma.ensa.queueservice.web.Views.CounterView;
import ma.ensa.queueservice.web.Views.QueueCreateRequest;
import ma.ensa.queueservice.web.Views.QueueRequest;
import ma.ensa.queueservice.web.Views.QueueView;
import ma.ensa.queueservice.web.Views.ScheduleRequest;
import ma.ensa.queueservice.web.Views.TicketView;
import ma.ensa.queueservice.web.Views.WeeklyHoursRequest;
import ma.ensa.queueservice.web.Views.WeeklyHoursView;
import ma.ensa.tiko.context.TenantAccessException;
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

    private final EstablishmentRepository sites;
    private final ServiceQueueRepository queues;
    private final TicketRepository tickets;
    private final WeeklyHoursRepository hours;
    // after the line moved: "bientôt votre tour" (QueueFeatures depends on this class, hence the provider)
    private final org.springframework.beans.factory.ObjectProvider<QueueFeatures> soon;
    // the organization's audit log, through the broker (AuditRecorded)
    private final ma.ensa.tiko.messaging.AuditTrail audit;

    public QueueService(EstablishmentRepository sites, ServiceQueueRepository queues,
                        TicketRepository tickets, WeeklyHoursRepository hours, org.springframework.beans.factory.ObjectProvider<QueueFeatures> soon,
                        ma.ensa.tiko.messaging.AuditTrail audit) {
        this.audit = audit;
        this.sites = sites;
        this.queues = queues;
        this.tickets = tickets;
        this.hours = hours;
        this.soon = soon;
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
        QueueView created = toView(queues.save(queue));
        audit.record(caller, "QUEUE_CREATED", queue.getName() + " (" + queue.getPrefix() + ")");
        return created;
    }

    public QueueView updateQueue(Long queueId, QueueRequest request) {
        TenantContext caller = manager();
        ServiceQueue queue = lockedQueue(queueId);
        queue.update(request.name(), request.prefix(), request.avgServiceMinutes(), request.counter());
        audit.record(caller, "QUEUE_UPDATED", queue.getName() + " (" + queue.getPrefix() + ")");
        return toView(queue);
    }

    /** A queue that already handed out tickets is history: it can be closed, not deleted. */
    public void deleteQueue(Long queueId) {
        TenantContext caller = manager();
        ServiceQueue queue = lockedQueue(queueId);
        if (tickets.existsByQueueId(queueId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "QUEUE_HAS_TICKETS");
        }
        queues.delete(queue);
        audit.record(caller, "QUEUE_DELETED", queue.getName() + " (" + queue.getPrefix() + ")");
    }

    // ---------------------------------------------------------------- counter

    @Transactional(readOnly = true)
    public CounterView counter(Long queueId) {
        staff();
        return counterView(queues.findById(queueId).orElseThrow(QueueService::notFound));
    }

    /** Closes whoever is at the counter as served, then calls the next waiting ticket. */
    public CounterView callNext(Long queueId) {
        staff();
        ServiceQueue queue = lockedQueue(queueId);
        if (!queue.isOpen()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "QUEUE_CLOSED");
        }
        tickets.findByQueueIdAndStatusOrderByNumberAsc(queueId, TicketStatus.CALLED).forEach(Ticket::serve);
        tickets.findFirstByQueueIdAndStatusOrderByNumberAsc(queueId, TicketStatus.WAITING).ifPresent(Ticket::call);
        tickets.flush();
        soon.ifAvailable(features -> features.notifySoon(queue));
        return counterView(queue);
    }

    public CounterView setOpen(Long queueId, boolean open) {
        staff();
        ServiceQueue queue = lockedQueue(queueId);
        queue.setOpen(open);
        return counterView(queue);
    }

    public CounterView serve(UUID ticketId) {
        staff();
        Ticket ticket = tickets.findById(ticketId).orElseThrow(QueueService::notFound);
        ticket.serve();
        return counterView(ticket.getQueue());
    }

    public CounterView noShow(UUID ticketId) {
        staff();
        Ticket ticket = tickets.findById(ticketId).orElseThrow(QueueService::notFound);
        ticket.noShow();
        return counterView(ticket.getQueue());
    }

    // ---------------------------------------------------------------- weekly hours of a site

    @Transactional(readOnly = true)
    public List<WeeklyHoursView> schedule(String siteId) {
        staff();
        return hours.findBySiteIdOrderByDayOfWeekAscOpensAtAsc(siteId).stream().map(QueueService::toView).toList();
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

    /** The queue row locked FOR UPDATE, read again (this transaction may hold an older copy of it). */
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    private ServiceQueue lockedQueue(Long id) {
        ServiceQueue queue = queues.findByIdForUpdate(id).orElseThrow(QueueService::notFound);
        entityManager.refresh(queue);
        return queue;
    }

    private static ResponseStatusException notFound() {
        // the same answer for "does not exist" and "belongs to someone else": ids are not to be probed
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "NOT_FOUND");
    }

    private CounterView counterView(ServiceQueue queue) {
        List<Ticket> called = tickets.findByQueueIdAndStatusOrderByNumberAsc(queue.getId(), TicketStatus.CALLED);
        TicketView current = called.isEmpty() ? null : toView(called.get(called.size() - 1));
        List<TicketView> waiting = tickets.findByQueueIdAndStatusOrderByNumberAsc(queue.getId(), TicketStatus.WAITING)
                .stream().map(this::toView).toList();
        return new CounterView(toView(queue), current, waiting);
    }

    private QueueView toView(ServiceQueue q) {
        long waiting = tickets.countByQueueIdAndStatus(q.getId(), TicketStatus.WAITING);
        return new QueueView(q.getId(), q.getSiteId(), q.getName(), q.getPrefix(), q.getCounter(), q.getAvgServiceMinutes(),
                waiting, waiting * q.getAvgServiceMinutes(), q.isOpen(), q.getPublicCode());
    }

    private TicketView toView(Ticket t) {
        ServiceQueue q = t.getQueue();
        long position = t.getStatus() == TicketStatus.WAITING
                ? tickets.countByQueueIdAndStatusAndNumberLessThan(q.getId(), TicketStatus.WAITING, t.getNumber()) + 1
                : 0;
        return new TicketView(t.getId(), t.getCode(), t.getStatus(), q.getId(), q.getName(), q.getCounter(),
                t.getOwnerName(), position, position * q.getAvgServiceMinutes(), t.getCreatedAt(), t.getCalledAt());
    }

    private static WeeklyHoursView toView(WeeklyHours interval) {
        return new WeeklyHoursView(interval.getDayOfWeek(), interval.getOpensAt().toString(), interval.getClosesAt().toString());
    }
}
