package ma.ensa.appointmentservice.web;

import ma.ensa.tiko.context.Module;

import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Backend-to-backend only (/internal/**, SERVICE callers, never routed by the gateway):
 * platform-service purges a cancelled organization's appointments. Row-level security lets the
 * PURGE context reach that organization only.
 */
@RestController
@RequestMapping("/internal/organizations")
public class InternalPurgeController {

    private final JdbcTemplate jdbc;
    private final TenantDatabase tenants;

    public InternalPurgeController(JdbcTemplate jdbc, TenantDatabase tenants) {
        this.jdbc = jdbc;
        this.tenants = tenants;
    }

    @Module(Module.NONE)
    @PostMapping("/{organizationId}/purge")
    @Transactional
    public Map<String, Integer> purge(@PathVariable String organizationId) {
        TenantContext purge = new TenantContext("platform-service", "", organizationId, "", "PURGE", List.of(), false);
        return tenants.as(purge, "", () -> {
            jdbc.update("DELETE FROM email_notice_outbox WHERE organization_id = ?", organizationId);
            return Map.of("appointments", jdbc.update("DELETE FROM appointment WHERE organization_id = ?", organizationId));
        });
    }
}
