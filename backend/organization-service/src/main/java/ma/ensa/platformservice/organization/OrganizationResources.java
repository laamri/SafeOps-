package ma.ensa.platformservice.organization;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import ma.ensa.platformservice.web.ApiException;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
@Transactional
public class OrganizationResources {
    public record ServiceInput(@NotBlank @Pattern(regexp = "[A-Z0-9_-]{1,32}") String code,
                               @NotBlank @Size(max = 120) String name, @NotNull @Size(max = 1000) String description,
                               @NotBlank @Pattern(regexp = "[A-Z0-9]{1,4}") String prefix,
                               @NotNull @Min(1) @Max(240) Integer durationMinutes, boolean appointmentEnabled,
                               boolean walkInEnabled, boolean active,
                               @Pattern(regexp = "[A-Za-z0-9_-]{1,32}") String queueCode,
                               // booking rules (left out: kept as they are; a new service gets the defaults)
                               @Min(5) @Max(240) Integer slotMinutes, @Min(1) @Max(100) Integer placesPerSlot,
                               @Min(0) @Max(365) Integer bookingFromDays, @Min(0) @Max(365) Integer bookingMaxDays) {
        public ServiceInput(String code, String name, String description, String prefix, Integer durationMinutes,
                            boolean appointmentEnabled, boolean walkInEnabled, boolean active, String queueCode) {
            this(code, name, description, prefix, durationMinutes, appointmentEnabled, walkInEnabled, active, queueCode, null, null, null, null);
        }
    }
    public record ServiceView(UUID id, String code, String name, String description, String prefix,
                              int durationMinutes, boolean appointmentEnabled, boolean walkInEnabled, boolean active, String queueCode, java.time.LocalTime opensAt, java.time.LocalTime closesAt,
                              Integer slotMinutes, Integer placesPerSlot, int bookingFromDays, int bookingMaxDays) {}
    public record CounterInput(@NotBlank @Pattern(regexp = "[A-Z0-9_-]{1,32}") String code,
                               @NotBlank @Size(max = 120) String name, boolean active, boolean maintenance,
                               @NotNull @Size(max = 200) List<@NotNull UUID> serviceIds) {}
    public record CounterView(UUID id, String code, String name, boolean active, boolean maintenance, List<UUID> serviceIds, java.time.LocalTime opensAt, java.time.LocalTime closesAt) {}
    public record CounterStation(UUID id, String code, String name, boolean active, boolean maintenance, List<Long> queueIds, List<UUID> serviceIds, java.time.LocalTime opensAt, java.time.LocalTime closesAt) {}
    public record CounterLinks(@NotNull UUID counterId, @NotNull List<@NotNull UUID> previous, @NotNull List<@NotNull UUID> desired) {}
    public record LinkChanges(@NotNull @Size(max = 200) List<@jakarta.validation.Valid CounterLinks> changes) {}
    public record Assignments(@NotNull @Size(max = 200) List<@NotNull UUID> serviceIds,
                              @NotNull @Size(max = 200) List<@NotNull UUID> counterIds) {}
    public record AgentView(UUID id, String name, boolean active, Assignments assignments) {}

    private final JdbcClient jdbc;
    private final OrganizationQueueDirectory queues;

    private final WorkspaceOnboarding workspace;

    public OrganizationResources(JdbcClient jdbc, OrganizationQueueDirectory queues, WorkspaceOnboarding workspace) {
        this.jdbc = jdbc;
        this.queues = queues;
        this.workspace = workspace;
    }

    private UUID admin() {
        var caller = TenantContextHolder.require().requireRole(TenantContext.ORG_ADMIN);
        if (!TenantContext.ORG_ADMIN.equals(caller.role())) throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN");
        return UUID.fromString(caller.organizationId());
    }

    private void lockOrganization(UUID org) {
        jdbc.sql("SELECT id FROM organization WHERE id = ? FOR UPDATE").param(org).query(UUID.class).optional()
                .orElseThrow(OrganizationResources::notFound);
    }

    @Transactional(readOnly = true)
    public List<ServiceView> services() {
        var caller = TenantContextHolder.require().requireRole(TenantContext.ORG_ADMIN, TenantContext.MANAGER, TenantContext.AGENT);
        return services(UUID.fromString(caller.organizationId()));
    }

    private List<ServiceView> services(UUID org) {
        return jdbc.sql("""
                SELECT id, code, name, description, prefix, duration_minutes, appointment_enabled, walk_in_enabled, active, queue_code, opens_at, closes_at,
                       slot_minutes, places_per_slot, booking_from_days, booking_max_days
                FROM organization_service_definition WHERE organization_id = ? ORDER BY name, id
                """).param(org).query(ServiceView.class).list();
    }

    public ServiceView saveService(UUID id, ServiceInput input) {
        UUID org = admin();
        lockOrganization(org);
        if (input.active() && !input.appointmentEnabled() && !input.walkInEnabled()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID");
        }
        if (input.bookingFromDays() != null && input.bookingMaxDays() != null && input.bookingFromDays() > input.bookingMaxDays()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_BOOKING_WINDOW");
        }
        // A metadata edit of an existing service preserves its public booking link.
        String queueCode = input.queueCode() != null || id == null ? input.queueCode() : findService(org, id).queueCode();
        Long queueId = queueCode == null ? null : queues.resolve(org, queueCode);
        if (queueId != null && jdbc.sql("""
                SELECT id FROM organization_service_definition
                WHERE organization_id=? AND queue_id=? AND id IS DISTINCT FROM ?::uuid
                """).params(org, queueId, id).query(UUID.class).optional().isPresent()) throw conflict();
        if (id == null) {
            id = UUID.randomUUID();
            int inserted = jdbc.sql("""
                    INSERT INTO organization_service_definition
                        (organization_id, id, code, name, description, prefix, duration_minutes, appointment_enabled, walk_in_enabled, active, queue_id, queue_code,
                         slot_minutes, places_per_slot, booking_from_days, booking_max_days)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, COALESCE(?, 0), COALESCE(?, 30)) ON CONFLICT (organization_id, code) DO NOTHING
                    """).params(org, id, input.code(), input.name().strip(), input.description().strip(), input.prefix(),
                            input.durationMinutes(), input.appointmentEnabled(), input.walkInEnabled(), input.active(), queueId, queueCode,
                            input.slotMinutes(), input.placesPerSlot(), input.bookingFromDays(), input.bookingMaxDays()).update();
            if (inserted == 0) throw conflict();
        } else {
            requireOwn(Owned.SERVICE, org, id);
            uniqueCode(Owned.SERVICE, org, id, input.code());
            jdbc.sql("""
                    UPDATE organization_service_definition SET code=?, name=?, description=?, prefix=?, duration_minutes=?,
                        appointment_enabled=?, walk_in_enabled=?, active=?, queue_id=?, queue_code=?,
                        slot_minutes=COALESCE(?, slot_minutes), places_per_slot=COALESCE(?, places_per_slot),
                        booking_from_days=COALESCE(?, booking_from_days), booking_max_days=COALESCE(?, booking_max_days)
                    WHERE organization_id=? AND id=?
                    """).params(input.code(), input.name().strip(), input.description().strip(), input.prefix(),
                            input.durationMinutes(), input.appointmentEnabled(), input.walkInEnabled(), input.active(), queueId, queueCode,
                            input.slotMinutes(), input.placesPerSlot(), input.bookingFromDays(), input.bookingMaxDays(), org, id).update();
        }
        return findService(org, id);
    }

    public ServiceView ensureServiceQueue(UUID id) {
        UUID org = admin();
        lockOrganization(org);
        var service = findService(org, id);
        if (service.queueCode() != null) return service;
        if (!service.active()) throw conflict();
        // an organization whose setup wizard was skipped has no site yet: its first one is created
        // here, as the wizard would, instead of leaving the service without a queue (closed, unseen)
        UUID site = activeSite(org).orElseGet(() -> UUID.fromString(workspace.provisionWorkspace()));
        return provisionQueue(org, site, service);
    }

    private java.util.Optional<UUID> activeSite(UUID org) {
        return jdbc.sql("SELECT id FROM site WHERE organization_id=? AND NOT read_only ORDER BY created_at, id LIMIT 1")
                .param(org).query(UUID.class).optional();
    }

    private ServiceView findService(UUID org, UUID id) {
        return services(org).stream().filter(row -> row.id().equals(id)).findFirst().orElseThrow(OrganizationResources::notFound);
    }

    private ServiceView provisionQueue(UUID org, UUID site, ServiceView service) {
        var queue = queues.provision(org, site, service);
        jdbc.sql("UPDATE organization_service_definition SET queue_id=?, queue_code=? WHERE organization_id=? AND id=?")
                .params(queue.id(), queue.publicCode(), org, service.id()).update();
        return findService(org, service.id());
    }

    public void deactivateService(UUID id) {
        UUID org = admin();
        lockOrganization(org);
        requireOwn(Owned.SERVICE, org, id);
        jdbc.sql("UPDATE organization_service_definition SET active=false WHERE organization_id=? AND id=?").params(org, id).update();
    }

    @Transactional(readOnly = true)
    public List<CounterView> counters() {
        return counters(admin());
    }

    @Transactional(readOnly = true)
    public List<CounterStation> counterStations() {
        var caller = TenantContextHolder.require().requireRole(TenantContext.ORG_ADMIN, TenantContext.MANAGER, TenantContext.AGENT);
        return counterStations(caller, TenantContext.AGENT.equals(caller.role()));
    }

    List<CounterStation> counterStations(TenantContext caller, boolean agentOnly) {
        return counterStations(caller, agentOnly, false);
    }

    List<CounterStation> counterStations(TenantContext caller, boolean agentOnly, boolean staffedOnly) {
        return jdbc.sql("""
                SELECT c.id, c.code, c.name, c.active, c.maintenance, c.opens_at, c.closes_at,
                    ARRAY(SELECT s.queue_id FROM organization_counter_service cs
                          JOIN organization_service_definition s ON s.organization_id=cs.organization_id AND s.id=cs.service_id
                          WHERE cs.organization_id=c.organization_id AND cs.counter_id=c.id
                            AND s.active AND s.queue_id IS NOT NULL
                            AND (NOT ? OR EXISTS (SELECT 1 FROM organization_agent_service aks
                                WHERE aks.organization_id=c.organization_id AND aks.membership_id=m.id AND aks.service_id=s.id))
                            AND (NOT ? OR EXISTS (SELECT 1 FROM organization_agent_service aks
                                JOIN organization_agent_counter akc ON akc.organization_id=aks.organization_id AND akc.membership_id=aks.membership_id
                                JOIN membership am ON am.organization_id=aks.organization_id AND am.id=aks.membership_id
                                WHERE aks.organization_id=c.organization_id AND aks.service_id=s.id AND akc.counter_id=c.id
                                  AND am.role='AGENT' AND am.active AND NOT am.read_only))
                          ORDER BY s.queue_id),
                    ARRAY(SELECT cs.service_id FROM organization_counter_service cs
                          WHERE cs.organization_id=c.organization_id AND cs.counter_id=c.id ORDER BY cs.service_id)
                FROM organization_counter c
                LEFT JOIN membership m ON m.organization_id=c.organization_id AND m.user_subject=?
                    AND m.role='AGENT' AND m.active AND NOT m.read_only
                WHERE c.organization_id=? AND (NOT ? OR EXISTS (
                    SELECT 1 FROM organization_agent_counter akc
                    WHERE akc.organization_id=c.organization_id AND akc.membership_id=m.id AND akc.counter_id=c.id))
                ORDER BY c.code, c.id
                """) .params(agentOnly, staffedOnly, caller.subject(), UUID.fromString(caller.organizationId()), agentOnly).query((row, i) -> new CounterStation(
                        row.getObject(1, UUID.class), row.getString(2), row.getString(3), row.getBoolean(4),
                        row.getBoolean(5), List.of((Long[]) row.getArray(8).getArray()),
                        agentOnly ? List.of() : List.of((UUID[]) row.getArray(9).getArray()), row.getObject(6, java.time.LocalTime.class), row.getObject(7, java.time.LocalTime.class))).list();
    }

    private List<CounterView> counters(UUID org) {
        return jdbc.sql("""
                SELECT c.id, c.code, c.name, c.active, c.maintenance, c.opens_at, c.closes_at,
                    ARRAY(SELECT service_id FROM organization_counter_service
                          WHERE organization_id=c.organization_id AND counter_id=c.id ORDER BY service_id) AS service_ids
                FROM organization_counter c WHERE c.organization_id = ? ORDER BY c.code, c.id
                """).param(org).query((row, i) -> new CounterView(row.getObject(1, UUID.class), row.getString(2), row.getString(3),
                        row.getBoolean(4), row.getBoolean(5), List.of((UUID[]) row.getArray(8).getArray()), row.getObject(6, java.time.LocalTime.class), row.getObject(7, java.time.LocalTime.class))).list();
    }

    public CounterView saveCounter(UUID id, CounterInput input) {
        UUID org = admin();
        lockOrganization(org);
        var serviceIds = input.serviceIds().stream().distinct().toList();
        serviceIds.forEach(service -> requireOwn(Owned.SERVICE, org, service));
        if (id == null) {
            id = UUID.randomUUID();
            int inserted = jdbc.sql("""
                    INSERT INTO organization_counter (organization_id,id,code,name,active,maintenance) VALUES (?,?,?,?,?,?)
                    ON CONFLICT (organization_id,code) DO NOTHING
                    """).params(org, id, input.code(), input.name().strip(), input.active(), input.maintenance()).update();
            if (inserted == 0) throw conflict();
        } else {
            requireOwn(Owned.COUNTER, org, id);
            uniqueCode(Owned.COUNTER, org, id, input.code());
            jdbc.sql("UPDATE organization_counter SET code=?, name=?, active=?, maintenance=? WHERE organization_id=? AND id=?")
                    .params(input.code(), input.name().strip(), input.active(), input.maintenance(), org, id).update();
        }
        replaceLinks(org, id, serviceIds);
        UUID saved = id;
        return counters(org).stream().filter(row -> row.id().equals(saved)).findFirst().orElseThrow(OrganizationResources::notFound);
    }

    public void saveLinks(LinkChanges input) {
        UUID org = admin();
        lockOrganization(org);
        for (var change : input.changes()) {
            var counter = counters(org).stream().filter(row -> row.id().equals(change.counterId())).findFirst()
                    .orElseThrow(OrganizationResources::notFound);
            if (!java.util.Set.copyOf(counter.serviceIds()).equals(java.util.Set.copyOf(change.previous()))) throw conflict();
            var desired = change.desired().stream().distinct().toList();
            desired.forEach(service -> requireOwn(Owned.SERVICE, org, service));
            replaceLinks(org, counter.id(), desired);
        }
    }

    private void replaceLinks(UUID org, UUID counter, List<UUID> serviceIds) {
        jdbc.sql("DELETE FROM organization_counter_service WHERE organization_id=? AND counter_id=?").params(org, counter).update();
        for (UUID service : serviceIds) {
            jdbc.sql("INSERT INTO organization_counter_service VALUES (?,?,?)").params(org, counter, service).update();
        }
    }

    public void deactivateCounter(UUID id) {
        UUID org = admin();
        lockOrganization(org);
        requireOwn(Owned.COUNTER, org, id);
        jdbc.sql("UPDATE organization_counter SET active=false WHERE organization_id=? AND id=?").params(org, id).update();
    }

    @Transactional(readOnly = true)
    public List<AgentView> agents() {
        return agents(admin());
    }

    private List<AgentView> agents(UUID org) {
        return jdbc.sql("""
                SELECT m.id, m.display_name, m.active AND NOT m.read_only,
                    ARRAY(SELECT service_id FROM organization_agent_service
                          WHERE organization_id=m.organization_id AND membership_id=m.id ORDER BY service_id),
                    ARRAY(SELECT counter_id FROM organization_agent_counter
                          WHERE organization_id=m.organization_id AND membership_id=m.id ORDER BY counter_id)
                FROM membership m WHERE m.organization_id=? AND m.role='AGENT' ORDER BY m.display_name, m.id
                """).param(org).query((row, i) -> new AgentView(row.getObject(1, UUID.class), row.getString(2), row.getBoolean(3),
                        new Assignments(List.of((UUID[]) row.getArray(4).getArray()), List.of((UUID[]) row.getArray(5).getArray())))).list();
    }

    public AgentView assign(UUID member, Assignments input) {
        UUID org = admin();
        lockOrganization(org);
        jdbc.sql("SELECT id FROM membership WHERE organization_id=? AND id=? AND role='AGENT' FOR UPDATE")
                .params(org, member).query(UUID.class).optional().orElseThrow(OrganizationResources::notFound);
        var serviceIds = input.serviceIds().stream().distinct().toList();
        var counterIds = input.counterIds().stream().distinct().toList();
        serviceIds.forEach(service -> requireOwn(Owned.SERVICE, org, service));
        counterIds.forEach(counter -> requireOwn(Owned.COUNTER, org, counter));
        jdbc.sql("DELETE FROM organization_agent_service WHERE organization_id=? AND membership_id=?").params(org, member).update();
        jdbc.sql("DELETE FROM organization_agent_counter WHERE organization_id=? AND membership_id=?").params(org, member).update();
        for (UUID service : serviceIds) {
            jdbc.sql("INSERT INTO organization_agent_service VALUES (?,?,?)").params(org, member, service).update();
        }
        for (UUID counter : counterIds) {
            jdbc.sql("INSERT INTO organization_agent_counter VALUES (?,?,?)").params(org, member, counter).update();
        }
        return agents(org).stream().filter(row -> row.id().equals(member)).findFirst().orElseThrow(OrganizationResources::notFound);
    }

    /**
     * The two tables the checks below read. Each query is written out once, so no part of a request
     * ever reaches the text of a query: identifiers from requests are bound parameters.
     */
    private enum Owned {
        SERVICE("SELECT id FROM organization_service_definition WHERE organization_id=? AND id=?",
                "SELECT id FROM organization_service_definition WHERE organization_id=? AND code=? AND id<>?"),
        COUNTER("SELECT id FROM organization_counter WHERE organization_id=? AND id=?",
                "SELECT id FROM organization_counter WHERE organization_id=? AND code=? AND id<>?");

        private final String byId;
        private final String byCode;

        Owned(String byId, String byCode) {
            this.byId = byId;
            this.byCode = byCode;
        }
    }

    private void requireOwn(Owned table, UUID org, UUID id) {
        jdbc.sql(table.byId).params(org, id)
                .query(UUID.class).optional().orElseThrow(OrganizationResources::notFound);
    }

    private void uniqueCode(Owned table, UUID org, UUID id, String code) {
        if (jdbc.sql(table.byCode)
                .params(org, code, id).query(UUID.class).optional().isPresent()) throw conflict();
    }

    private static ApiException notFound() { return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND"); }
    private static ApiException conflict() { return new ApiException(HttpStatus.CONFLICT, "CONFLICT"); }
}
