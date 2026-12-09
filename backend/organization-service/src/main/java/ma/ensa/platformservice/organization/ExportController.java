package ma.ensa.platformservice.organization;

import ma.ensa.platformservice.billing.Platform;
import ma.ensa.tiko.context.Module;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextHolder;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The FULL export of the organization's platform data (organization, sites, team, invoices,
 * payments, audit log), for its ORG_ADMIN, on every plan and whatever the status: an organization
 * can always take its data before a cancellation. queue-service and appointment-service export
 * their own data the same way.
 */
@RestController
public class ExportController {

    private final JdbcClient jdbc;
    private final Platform platform;

    public ExportController(JdbcClient jdbc, Platform platform) {
        this.jdbc = jdbc;
        this.platform = platform;
    }

    @Module(Module.NONE)
    @GetMapping("/api/platform/export/full")
    @Transactional(readOnly = true)
    public Map<String, Object> full() {
        TenantContext caller = TenantContextHolder.require().requireRole(TenantContext.ORG_ADMIN);
        UUID org = UUID.fromString(caller.organizationId());
        Map<String, Object> all = new LinkedHashMap<>();
        all.put("organization", rows("SELECT id, name, type, plan_code, status, due_date, created_at FROM organization WHERE id = ?", org));
        all.put("sites", rows("SELECT id, name, city, address, short_name, opens_at::text, closes_at::text, read_only, created_at FROM site WHERE organization_id = ? ORDER BY created_at", org));
        all.put("team", rows("""
                SELECT m.id, m.display_name, m.email, m.role, m.active, m.read_only, m.created_at,
                       coalesce(array_to_string(array_agg(ms.site_id::text) FILTER (WHERE ms.site_id IS NOT NULL), ','), '') AS sites
                FROM membership m LEFT JOIN membership_site ms ON ms.membership_id = m.id
                WHERE m.organization_id = ? GROUP BY m.id ORDER BY m.created_at""", org));
        // billing is the platform's (PLATFORM context): the organization reads its own rows
        all.put("invoices", platform.run(() -> rows("SELECT number, kind, plan_code, period_start, period_end, amount_minor, currency, due_date, status, paid_at FROM invoice WHERE organization_id = ? ORDER BY issued_at", org)));
        all.put("payments", platform.run(() -> rows("SELECT id, provider, amount_minor, currency, status, created_at, succeeded_at FROM payment WHERE organization_id = ? ORDER BY created_at", org)));
        all.put("auditLog", rows("SELECT at, actor, code, detail FROM audit_log WHERE organization_id = ? ORDER BY at", org));
        return all;
    }

    private List<Map<String, Object>> rows(String sql, UUID org) {
        return jdbc.sql(sql).param(org).query().listOfRows();
    }
}
