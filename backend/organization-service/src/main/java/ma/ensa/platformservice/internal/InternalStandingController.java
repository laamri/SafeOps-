package ma.ensa.platformservice.internal;

import ma.ensa.tiko.context.Module;

import ma.ensa.platformservice.billing.Platform;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Backend-to-backend only (/internal/**, SERVICE callers): queue-service and appointment-service
 * ask, at each ticket or appointment creation, the organization's REAL status and whether the
 * site may take new work. Read from the database each time, never cached.
 */
@RestController
@RequestMapping("/internal/organizations")
public class InternalStandingController {

    public record Standing(String status, boolean siteKnown, boolean siteReadOnly, List<String> modules) {
        static final Standing UNKNOWN = new Standing("", false, false, List.of());
    }

    private final JdbcClient jdbc;
    private final Platform platform;

    public InternalStandingController(JdbcClient jdbc, Platform platform) {
        this.jdbc = jdbc;
        this.platform = platform;
    }

    @Module(Module.NONE)
    @GetMapping("/{organizationId}/standing")
    public Standing standing(@PathVariable String organizationId, @RequestParam(name = "site", required = false) String siteId) {
        UUID organization;
        try {
            organization = UUID.fromString(organizationId);
        } catch (IllegalArgumentException e) {
            return Standing.UNKNOWN;
        }
        return platform.run(() -> {
            String status = jdbc.sql("SELECT status FROM organization WHERE id = ?").param(organization).query(String.class).optional().orElse(null);
            if (status == null) {
                return Standing.UNKNOWN;
            }
            List<String> modules = jdbc.sql("SELECT p.modules FROM organization o JOIN plan p ON p.code = o.plan_code WHERE o.id = ?")
                    .param(organization).query((rs, i) -> java.util.Arrays.asList((String[]) rs.getArray(1).getArray())).single();
            record Site(boolean readOnly) {
            }
            Site site = siteId == null || siteId.isBlank() ? null : jdbc.sql("SELECT read_only FROM site WHERE organization_id = ? AND id::text = ?")
                    .params(organization, siteId).query((rs, i) -> new Site(rs.getBoolean(1))).optional().orElse(null);
            return new Standing(status, site != null, site != null && site.readOnly(), modules);
        });
    }
}
