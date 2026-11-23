package ma.ensa.queueservice.domain;

import ma.ensa.queueservice.web.Views.CounterView;
import ma.ensa.queueservice.web.Views.DayStats;
import ma.ensa.queueservice.web.Views.FullStats;
import ma.ensa.queueservice.web.Views.QueueStats;
import ma.ensa.queueservice.web.Views.SimpleStats;
import ma.ensa.tiko.context.Module;
import ma.ensa.tiko.context.OrganizationEmails;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextHolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

import static ma.ensa.tiko.context.TenantContext.AGENT;
import static ma.ensa.tiko.context.TenantContext.MANAGER;
import static ma.ensa.tiko.context.TenantContext.ORG_ADMIN;

/**
 * The plan modules of queue-service: ticket transfer (TICKET_TRANSFER), regular CSV export
 * (EXPORT), full statistics (FULL_STATS), "bientôt votre tour" e-mails (REMINDERS); and, on every
 * plan, simple statistics and the FULL export. The endpoint's @Module is checked before the
 * handler runs; rows are filtered by row-level security as everywhere.
 */
@Service
@Transactional
public class QueueFeatures {

    private static final Logger log = LoggerFactory.getLogger(QueueFeatures.class);
    static final ZoneId ZONE = ZoneId.of("Africa/Casablanca");
    /** "Bientôt votre tour": sent when the ticket is this close to the counter (1 = next). */
    static final int SOON_POSITION = 3;

    private final ServiceQueueRepository queues;
    private final TicketRepository tickets;
    private final WeeklyHoursRepository hours;
    private final QueueService counters;
    private final OrganizationEmails emails;
    private final ma.ensa.tiko.messaging.AuditTrail audit;
    private final Clock clock;

    public QueueFeatures(ServiceQueueRepository queues, TicketRepository tickets, WeeklyHoursRepository hours, QueueService counters,
                         OrganizationEmails emails, java.util.Optional<Clock> clock, ma.ensa.tiko.messaging.AuditTrail audit) {
        this.audit = audit;
        this.queues = queues;
        this.tickets = tickets;
        this.hours = hours;
        this.counters = counters;
        this.emails = emails;
        this.clock = clock.orElse(Clock.system(ZONE));
    }

    // ---------------------------------------------------------------- transfer (TICKET_TRANSFER)

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    public CounterView transfer(UUID ticketId, Long toQueueId) {
        TenantContext caller = TenantContextHolder.require().requireRole(AGENT, MANAGER, ORG_ADMIN);
        Ticket ticket = tickets.findById(ticketId).orElseThrow(QueueFeatures::notFound);
        ServiceQueue from = ticket.getQueue();
        if (from.getId().equals(toQueueId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID");
        }
        // the target must be visible to the caller (row-level security: their organization and sites)
        ServiceQueue target = queues.findByIdForUpdate(toQueueId).orElseThrow(QueueFeatures::notFound);
        entityManager.refresh(target); // locked now: read the current numbering
        if (!target.isOpen()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "QUEUE_CLOSED");
        }
        String before = ticket.getCode();
        ticket.transferTo(target, target.nextNumber());
        tickets.flush();
        audit.record(caller, "TICKET_TRANSFERRED", before + " " + from.getName() + " -> " + ticket.getCode() + " " + target.getName());
        notifySoon(from);
        notifySoon(target);
        return counters.counter(from.getId());
    }

    // ---------------------------------------------------------------- "bientôt votre tour" (REMINDERS)

    /**
     * After the line moved: the waiting tickets now close to the counter, with an e-mail, not yet
     * told, are told once - when the organization's plan has REMINDERS. A failure to send never
     * blocks the counter.
     */
    public void notifySoon(ServiceQueue queue) {
        TenantContext caller = TenantContextHolder.current().orElse(null);
        if (caller == null || !caller.hasModule(Module.REMINDERS)) {
            return;
        }
        List<Ticket> waiting = tickets.findByQueueIdAndStatusOrderByNumberAsc(queue.getId(), TicketStatus.WAITING);
        for (int i = 0; i < Math.min(SOON_POSITION, waiting.size()); i++) {
            Ticket t = waiting.get(i);
            if (t.getCustomerEmail() == null || t.isSoonNotified()) {
                continue;
            }
            try {
                emails.send(t.getOrganizationId(), t.getCustomerEmail(), "Bientôt votre tour - " + t.getCode(),
                        "Bonjour,\n\nVotre ticket " + t.getCode() + " (" + queue.getName() + ") sera appelé bientôt : "
                                + (i == 0 ? "vous êtes le prochain." : i + " personne(s) avant vous.")
                                + "\nMerci de vous rapprocher du guichet " + queue.getCounter() + ".");
                t.markSoonNotified();
            } catch (RuntimeException e) {
                log.warn("'bientôt votre tour' not sent for ticket {}: {}", t.getId(), e.getMessage());
            }
        }
    }

    // ---------------------------------------------------------------- exports

    /** Regular export (EXPORT): the site's tickets over a period, as CSV. Recorded in the audit log. */
    @Transactional
    public String exportCsv(String siteId, LocalDate from, LocalDate to) {
        TenantContext caller = TenantContextHolder.require().requireRole(MANAGER, ORG_ADMIN);
        audit.record(caller, "DATA_EXPORTED", "tickets CSV " + from + " - " + to);
        Instant start = from.atStartOfDay(ZONE).toInstant();
        Instant end = to.plusDays(1).atStartOfDay(ZONE).toInstant();
        StringBuilder csv = new StringBuilder("code;queue;status;customer;taken_at;called_at;closed_at\n");
        for (Ticket t : tickets.findBySiteIdAndCreatedAtBetweenOrderByCreatedAtAsc(siteId, start, end)) {
            csv.append(String.join(";", cell(t.getCode()), cell(t.getQueue().getName()), t.getStatus().name(), cell(t.getOwnerName()),
                    time(t.getCreatedAt()), time(t.getCalledAt()), time(t.getClosedAt()))).append('\n');
        }
        return csv.toString();
    }

    /** The FULL export (every plan, ORG_ADMIN): every queue, ticket and opening hour of the organization. */
    @Transactional
    public Map<String, Object> exportFull() {
        TenantContext caller = TenantContextHolder.require().requireRole(ORG_ADMIN);
        audit.record(caller, "DATA_EXPORTED", "full export: queues and tickets");
        Map<String, Object> all = new LinkedHashMap<>();
        all.put("queues", queues.findAll().stream().map(q -> Map.<String, Object>of("id", q.getId(), "siteId", q.getSiteId(), "name", q.getName(),
                "prefix", q.getPrefix(), "counter", q.getCounter(), "open", q.isOpen())).toList());
        all.put("tickets", tickets.findAllByOrderByCreatedAtAsc().stream().map(t -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", t.getId());
            row.put("code", t.getCode());
            row.put("queueId", t.getQueue().getId());
            row.put("siteId", t.getSiteId());
            row.put("status", t.getStatus());
            row.put("customerName", t.getOwnerName());
            row.put("customerEmail", t.getCustomerEmail());
            row.put("takenAt", t.getCreatedAt());
            row.put("calledAt", t.getCalledAt());
            row.put("closedAt", t.getClosedAt());
            return row;
        }).toList());
        all.put("openingHours", hours.findAll().stream().map(h -> Map.<String, Object>of("siteId", h.getSiteId(), "dayOfWeek", h.getDayOfWeek(),
                "opensAt", h.getOpensAt().toString(), "closesAt", h.getClosesAt().toString())).toList());
        return all;
    }

    // ---------------------------------------------------------------- statistics

    /** Simple statistics, every plan: today in Casablanca. */
    @Transactional(readOnly = true)
    public SimpleStats simple(String siteId) {
        TenantContextHolder.require().requireRole(AGENT, MANAGER, ORG_ADMIN);
        LocalDate today = LocalDate.now(clock.withZone(ZONE));
        List<Ticket> day = tickets.findBySiteIdAndCreatedAtBetweenOrderByCreatedAtAsc(siteId, today.atStartOfDay(ZONE).toInstant(),
                today.plusDays(1).atStartOfDay(ZONE).toInstant());
        long waiting = queues.findBySiteIdOrderByIdAsc(siteId).stream().mapToLong(q -> tickets.countByQueueIdAndStatus(q.getId(), TicketStatus.WAITING)).sum();
        return new SimpleStats(today.toString(), waiting, count(day, TicketStatus.SERVED), count(day, TicketStatus.NO_SHOW),
                count(day, TicketStatus.CANCELLED), day.size());
    }

    /** Full statistics (FULL_STATS): per day, per queue, average wait, busiest hour (at most 92 days). */
    @Transactional(readOnly = true)
    public FullStats full(String siteId, LocalDate from, LocalDate to) {
        TenantContextHolder.require().requireRole(MANAGER, ORG_ADMIN);
        if (to.isBefore(from) || from.plusDays(92).isBefore(to)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID");
        }
        List<Ticket> all = tickets.findBySiteIdAndCreatedAtBetweenOrderByCreatedAtAsc(siteId, from.atStartOfDay(ZONE).toInstant(),
                to.plusDays(1).atStartOfDay(ZONE).toInstant());
        Map<LocalDate, List<Ticket>> byDay = new TreeMap<>(all.stream().collect(Collectors.groupingBy(t -> LocalDate.ofInstant(t.getCreatedAt(), ZONE))));
        List<DayStats> days = new ArrayList<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            List<Ticket> list = byDay.getOrDefault(d, List.of());
            days.add(new DayStats(d.toString(), list.size(), count(list, TicketStatus.SERVED), count(list, TicketStatus.NO_SHOW),
                    count(list, TicketStatus.CANCELLED), averageWait(list)));
        }
        Map<Long, List<Ticket>> byQueue = all.stream().collect(Collectors.groupingBy(t -> t.getQueue().getId(), TreeMap::new, Collectors.toList()));
        List<QueueStats> perQueue = byQueue.values().stream().map(list -> new QueueStats(list.get(0).getQueue().getId(),
                list.get(0).getQueue().getName(), list.size(), count(list, TicketStatus.SERVED), averageWait(list))).toList();
        Integer busiest = all.stream().collect(Collectors.groupingBy(t -> t.getCreatedAt().atZone(ZONE).getHour(), Collectors.counting()))
                .entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
        return new FullStats(from.toString(), to.toString(), days, perQueue, busiest);
    }

    private static long count(List<Ticket> list, TicketStatus status) {
        return list.stream().filter(t -> t.getStatus() == status).count();
    }

    /** Minutes between taking the ticket and being called, for the tickets that were called. */
    private static Long averageWait(List<Ticket> list) {
        List<Long> waits = list.stream().filter(t -> t.getCalledAt() != null)
                .map(t -> Duration.between(t.getCreatedAt(), t.getCalledAt()).toMinutes()).toList();
        return waits.isEmpty() ? null : Math.round(waits.stream().mapToLong(Long::longValue).average().orElse(0));
    }

    private static String cell(String value) {
        return value == null ? "" : "\"" + value.replace("\"", "\"\"") + "\"";
    }

    private static String time(Instant instant) {
        return instant == null ? "" : DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(instant.atZone(ZONE));
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "NOT_FOUND");
    }
}
