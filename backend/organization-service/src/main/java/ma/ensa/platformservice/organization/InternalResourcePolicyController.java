package ma.ensa.platformservice.organization;

import ma.ensa.platformservice.web.ApiException;
import ma.ensa.tiko.context.Module;
import ma.ensa.tiko.context.QueueServicePolicy;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextHolder;
import ma.ensa.tiko.context.TenantDatabase;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

@RestController
public class InternalResourcePolicyController {
    private final JdbcClient jdbc;
    private final TenantDatabase tenants;
    private final OrganizationResources resources;

    public InternalResourcePolicyController(JdbcClient jdbc, TenantDatabase tenants, OrganizationResources resources) {
        this.jdbc = jdbc;
        this.tenants = tenants;
        this.resources = resources;
    }

    @Module(Module.NONE)
    @GetMapping("/internal/organizations/{organization}/booking-capacity")
    @Transactional(readOnly = true)
    public List<OrganizationResources.CounterStation> capacity(@PathVariable UUID organization) {
        if (!"queue-service".equals(TenantContextHolder.require().subject())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN");
        }
        var scope = new TenantContext("queue-service", "", organization.toString(), "", TenantContext.ORG_ADMIN, List.of(), true);
        return tenants.as(scope, "", () -> resources.counterStations(scope, false, true));
    }

    @Module(Module.NONE)
    @GetMapping("/internal/organizations/{organization}/agent-stations")
    @Transactional(readOnly = true)
    public List<OrganizationResources.CounterStation> stations(@PathVariable UUID organization,
            @org.springframework.web.bind.annotation.RequestParam String subject) {
        if (!"queue-service".equals(TenantContextHolder.require().subject())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN");
        }
        var scope = new TenantContext(subject, "", organization.toString(), "", TenantContext.AGENT, List.of(), true);
        return tenants.as(scope, "", () -> resources.counterStations(scope, true));
    }

    @Module(Module.NONE)
    @GetMapping("/internal/organizations/{organization}/queue-policies/{queueId}")
    @Transactional(readOnly = true)
    public QueueServicePolicy get(@PathVariable UUID organization, @PathVariable long queueId) {
        if (!"queue-service".equals(TenantContextHolder.require().subject())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN");
        }
        var scope = new TenantContext("queue-service", "", organization.toString(), "", "RESOURCE_READER", List.of(), true);
        return tenants.as(scope, "", () -> {
            var stations = jdbc.sql("""
                    SELECT c.id, c.name, c.active, c.maintenance
                    FROM organization_counter c
                    JOIN organization_counter_service cs ON cs.organization_id=c.organization_id AND cs.counter_id=c.id
                    JOIN organization_service_definition s ON s.organization_id=cs.organization_id AND s.id=cs.service_id
                    WHERE c.organization_id=? AND s.queue_id=? AND s.active
                    """).params(organization, queueId).query(QueueServicePolicy.Station.class).list();
            return jdbc.sql("""
                    SELECT s.name, s.prefix, s.duration_minutes, COALESCE(s.active,true),
                           COALESCE(s.appointment_enabled,true), COALESCE(s.walk_in_enabled,true),
                           COALESCE(s.opens_at,o.workspace_opens_at), COALESCE(s.closes_at,o.workspace_closes_at), o.workspace_color,
                           EXISTS (SELECT 1 FROM organization_counter c WHERE c.organization_id=o.id), s.opens_at IS NOT NULL
                    FROM organization o LEFT JOIN organization_service_definition s
                        ON s.organization_id=o.id AND s.queue_id=?
                    WHERE o.id=?
                    """).params(queueId, organization).query((row, index) -> new QueueServicePolicy(
                            row.getString(1), row.getString(2), row.getObject(3, Integer.class), row.getBoolean(4),
                            row.getBoolean(5), row.getBoolean(6), row.getObject(7, LocalTime.class).toString(),
                            row.getObject(8, LocalTime.class).toString(), row.getString(9),
                            stations, row.getBoolean(10), row.getBoolean(11))).optional().orElseGet(QueueServicePolicy::legacy);
        });
    }
}
