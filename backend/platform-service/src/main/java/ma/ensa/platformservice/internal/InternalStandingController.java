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

    /** What a customer may see of a site: no status, plan or billing. 404 for a site of another organization. */
    public record Card(String organizationType, String siteName, String city, String address, String shortName,
                       String color, String tint, String opensAt, String closesAt) {
    }

    @Module(Module.NONE)
    @GetMapping("/{organizationId}/sites/{siteId}/card")
    public org.springframework.http.ResponseEntity<Card> card(@PathVariable String organizationId, @PathVariable String siteId) {
        UUID organization;
        UUID site;
        try {
            organization = UUID.fromString(organizationId);
            site = UUID.fromString(siteId);
        } catch (IllegalArgumentException e) {
            return org.springframework.http.ResponseEntity.notFound().build();
        }
        return platform.run(() -> jdbc.sql("""
                        SELECT o.type, s.name, s.city, s.address, s.short_name, s.color, s.tint, s.opens_at::text, s.closes_at::text
                        FROM site s JOIN organization o ON o.id = s.organization_id WHERE s.organization_id = ? AND s.id = ?""")
                .params(organization, site)
                .query((rs, i) -> new Card(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getString(7), hhmm(rs.getString(8)), hhmm(rs.getString(9))))
                .optional().map(org.springframework.http.ResponseEntity::ok)
                .orElseGet(() -> org.springframework.http.ResponseEntity.notFound().build()));
    }

    private static String hhmm(String time) {
        return time == null || time.length() < 5 ? time : time.substring(0, 5);
    }
}
