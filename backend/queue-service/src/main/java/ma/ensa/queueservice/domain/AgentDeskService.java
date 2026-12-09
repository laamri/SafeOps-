package ma.ensa.queueservice.domain;

import ma.ensa.queueservice.web.Views.AgentDesk;
import ma.ensa.queueservice.web.Views.StationTicket;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
@Transactional
public class AgentDeskService {
    private static final ZoneId TIME_ZONE = ZoneId.of("Africa/Casablanca");

    @org.springframework.beans.factory.annotation.Value("${tiko.queue.call-timeout-seconds:120}")
    private long callTimeoutSeconds;
    @org.springframework.beans.factory.annotation.Value("${tiko.queue.appointment-priority-seconds:300}")
    private long appointmentPrioritySeconds;
    @org.springframework.beans.factory.annotation.Value("${tiko.queue.walk-in-capacity-reserve-percent:0}")
    private int walkInReservePercent;

    private final JdbcTemplate jdbc;
    private final OrganizationQueuePolicies policies;
    private final QueueService service;
    private final ServiceQueueRepository queues;
    private final TicketRepository tickets;

    public AgentDeskService(JdbcTemplate jdbc, OrganizationQueuePolicies policies, QueueService service,
                            ServiceQueueRepository queues, TicketRepository tickets) {
        this.jdbc = jdbc;
        this.policies = policies;
        this.service = service;
        this.queues = queues;
        this.tickets = tickets;
    }

    private record Desk(UUID counter, boolean paused) {}

    public AgentDesk synchronize(UUID counter, Boolean paused, boolean release) {
        var caller = TenantContextHolder.require().requireRole(TenantContext.AGENT);
        if (!TenantContext.AGENT.equals(caller.role())) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "FORBIDDEN");
        var stations = policies.stations(caller);
        var org = caller.organizationId();
        var agent = caller.subject();
        Instant now = Instant.now();

        // Serialize station and ticket selection inside one tenant, including competing agents.
        jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) connection -> {
            try (var lock = connection.prepareStatement("SELECT pg_advisory_xact_lock(hashtext(?), 32071)")) {
                lock.setString(1, org);
                lock.execute();
            }
            return null;
        });
        var desk = desk(org, agent);
        var current = desk == null ? null : activeTicket(desk.counter());
        if (release || (counter != null && desk != null && !counter.equals(desk.counter()))) {
            if (current != null) throw new ResponseStatusException(HttpStatus.CONFLICT, "COUNTER_OCCUPIED");
            jdbc.update("DELETE FROM agent_desk WHERE organization_id=? AND agent_subject=?", org, agent);
            desk = null;
        }
        if (release) return snapshot("CLOSED", null, null, List.of(), agent, now);
        if (counter == null && desk != null) counter = desk.counter();
        if (counter == null) return snapshot("CLOSED", null, null, List.of(), agent, now);

        UUID chosen = counter;
        var station = stations.stream().filter(row -> row.id().equals(chosen)).findFirst().orElse(null);
        if (desk == null && (station == null || !station.active() || station.maintenance())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "FORBIDDEN");
        }
        if (desk == null) {
            var holder = jdbc.query("""
                    SELECT agent_subject FROM agent_desk WHERE organization_id=? AND counter_id=? AND expires_at>now()
                    """, (rs, row) -> rs.getString(1), org, counter);
            if (!holder.isEmpty() || activeTicket(counter) != null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "COUNTER_OCCUPIED");
            }
            jdbc.update("DELETE FROM agent_desk WHERE organization_id=? AND counter_id=?", org, counter);
        }
        boolean onPause = paused != null ? paused : desk != null && desk.paused();
        if (current != null && Boolean.TRUE.equals(paused)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "COUNTER_OCCUPIED");
        }
        jdbc.update("""
                INSERT INTO agent_desk (organization_id, agent_subject, counter_id, paused, expires_at)
                VALUES (?, ?, ?, ?, now() + interval '30 seconds')
                ON CONFLICT (organization_id, agent_subject) DO UPDATE
                SET paused=EXCLUDED.paused, expires_at=EXCLUDED.expires_at
                """, org, agent, counter, onPause);
        List<ServiceQueue> compatible = station == null ? List.of() : queues.findAllById(station.queueIds());
        if (current != null && !current.canBeStartedBy(agent)) throw new ResponseStatusException(HttpStatus.CONFLICT, "COUNTER_OCCUPIED");
        if (station != null) {
            jdbc.update("UPDATE agent_desk SET queue_ids=string_to_array(?, ',')::bigint[] WHERE organization_id=? AND agent_subject=?",
                    station.queueIds().stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(",")), org, agent);
        }
        if (current != null) return snapshot(current.getStatus() == TicketStatus.CALLED ? "RESERVED" : "BUSY", counter, current, compatible, agent, now);
        if (station == null || !station.active() || station.maintenance()) return snapshot("UNAVAILABLE", counter, null, compatible, agent, now);
        if (onPause) return snapshot("PAUSED", counter, null, compatible, agent, now);

        var eligible = new ArrayList<Long>();
        var reservedForWalkIn = new ArrayList<Long>();
        LocalTime local = now.atZone(TIME_ZONE).toLocalTime();
        if (station.opensAt() != null && !new ma.ensa.tiko.context.ResourceHours(station.opensAt(), station.closesAt()).permits(local, local)) {
            return snapshot("UNAVAILABLE", counter, null, compatible, agent, now);
        }
        for (var queue : compatible) {
            if (!queue.isOpen()) continue;
            var policy = policies.forQueue(queue);
            if (!queue.isPublished(policy)) continue;
            if (policy.opensAt() != null && (local.isBefore(LocalTime.parse(policy.opensAt()))
                    || !local.isBefore(LocalTime.parse(policy.closesAt())))) continue;
            eligible.add(queue.getId());
            int reserve = Math.clamp(walkInReservePercent, 0, 100);
            long bucket = Math.floorMod(now.getEpochSecond() / 900 + station.id().hashCode(), 100);
            if (bucket < reserve && policy.walkInEnabled() && policy.appointmentEnabled()) reservedForWalkIn.add(queue.getId());
        }
        if (!eligible.isEmpty()) {
            var candidate = tickets.nextEligible(eligible, reservedForWalkIn.isEmpty() ? List.of(-1L) : reservedForWalkIn, appointmentPrioritySeconds);
            if (candidate.isPresent()) {
                current = tickets.findByIdForUpdate(candidate.get().getId())
                        .filter(ticket -> ticket.getStatus() == TicketStatus.WAITING && eligible.contains(ticket.getQueue().getId()))
                        .orElse(null);
                if (current != null) {
                    current.reserve(counter, station.code() + " · " + station.name(), agent, now.plusSeconds(Math.max(1, callTimeoutSeconds)));
                    tickets.flush();
                    service.notifyCustomer(current, "C'est votre tour",
                            "Présentez le ticket " + current.getCode() + " au guichet " + station.code() + ".");
                }
            }
        }
        return snapshot(current == null ? "AVAILABLE" : "RESERVED", counter, current, compatible, agent, now);
    }

    @Transactional(readOnly = true)
    public List<ma.ensa.queueservice.web.Views.CounterPresence> presence() {
        var caller = TenantContextHolder.require().requireRole(TenantContext.ORG_ADMIN, TenantContext.MANAGER);
        return jdbc.query("""
                SELECT counter_id, paused FROM agent_desk WHERE organization_id=? AND expires_at>now()
                """, (rs, row) -> new ma.ensa.queueservice.web.Views.CounterPresence(rs.getObject(1, UUID.class), rs.getBoolean(2)),
                caller.organizationId());
    }

    private Desk desk(String org, String agent) {
        return jdbc.query("SELECT counter_id, paused FROM agent_desk WHERE organization_id=? AND agent_subject=?",
                (rs, row) -> new Desk(rs.getObject(1, UUID.class), rs.getBoolean(2)), org, agent).stream().findFirst().orElse(null);
    }

    private Ticket activeTicket(UUID counter) {
        return tickets.findFirstByAssignedCounterIdAndStatusIn(counter, QueueService.OCCUPIED).orElse(null);
    }

    private AgentDesk snapshot(String state, UUID counter, Ticket ticket, List<ServiceQueue> compatible, String agent, Instant now) {
        return new AgentDesk(state, counter, ticket == null ? null : view(ticket),
                compatible.stream().map(service::toView).toList(),
                tickets.findTop30ByServiceAgentSubjectAndStatusOrderByClosedAtDesc(agent, TicketStatus.SERVED)
                        .stream().map(AgentDeskService::view).toList(), now);
    }

    private static StationTicket view(Ticket ticket) {
        return new StationTicket(ticket.getId(), ticket.getCode(), ticket.getQueue().getName(), ticket.getOwnerName(),
                ticket.getStatus(), ticket.getServiceStartedAt(), ticket.getCallExpiresAt());
    }
}
