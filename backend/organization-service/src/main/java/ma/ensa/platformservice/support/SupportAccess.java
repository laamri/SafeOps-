package ma.ensa.platformservice.support;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import ma.ensa.platformservice.billing.Platform;
import ma.ensa.platformservice.web.ApiException;
import ma.ensa.tiko.context.Module;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Support access. The organization's ORG_ADMIN grants it, for a limited time (24 hours by
 * default, 72 at most), and may revoke it. While a grant is active, the provider's staff may READ
 * the organization's data (as SUPPORT, read-only everywhere); every use is written to the
 * organization's audit log, which the organization sees. Without a grant: nothing.
 */
@Service
@Transactional
public class SupportAccess {

    public record Grant(UUID id, OffsetDateTime grantedAt, String grantedBy, OffsetDateTime expiresAt, OffsetDateTime revokedAt,
                        String revokedBy, boolean active, long uses) {
    }

    private final JdbcClient jdbc;
    private final Platform platform;
    private final Clock clock;

    public SupportAccess(JdbcClient jdbc, Platform platform, Clock clock) {
        this.jdbc = jdbc;
        this.platform = platform;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<Grant> grants() {
        UUID org = admin();
        OffsetDateTime now = OffsetDateTime.now(clock);
        long uses = jdbc.sql("SELECT count(*) FROM audit_log WHERE organization_id = ? AND code = 'SUPPORT_ACCESS_USED'").param(org).query(Long.class).single();
        return jdbc.sql("SELECT * FROM support_grant WHERE organization_id = ? ORDER BY granted_at DESC").param(org)
                .query((rs, i) -> {
                    OffsetDateTime expires = rs.getObject("expires_at", OffsetDateTime.class);
                    OffsetDateTime revoked = rs.getObject("revoked_at", OffsetDateTime.class);
                    return new Grant((UUID) rs.getObject("id"), rs.getObject("granted_at", OffsetDateTime.class), rs.getString("granted_by"),
                            expires, revoked, rs.getString("revoked_by"), revoked == null && expires.isAfter(now), uses);
                }).list();
    }

    public List<Grant> grant(int hours) {
        UUID org = admin();
        if (hours < 1 || hours > 72) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID");
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        String actor = actor();
        platform.run(() -> {
            // one grant at a time: a new one replaces the active one
            jdbc.sql("UPDATE support_grant SET revoked_at = ?, revoked_by = ? WHERE organization_id = ? AND revoked_at IS NULL AND expires_at > ?")
                    .params(now, actor, org, now).update();
            jdbc.sql("INSERT INTO support_grant (id, organization_id, granted_by, granted_at, expires_at) VALUES (?, ?, ?, ?, ?)")
                    .params(UUID.randomUUID(), org, actor, now, now.plus(Duration.ofHours(hours))).update();
        });
        platform.audit(org, actor, "SUPPORT_ACCESS_GRANTED", hours + "h");
        return grants();
    }

    public List<Grant> revoke(UUID id) {
        UUID org = admin();
        String actor = actor();
        int changed = platform.run(() -> jdbc.sql("UPDATE support_grant SET revoked_at = ?, revoked_by = ? WHERE id = ? AND organization_id = ? AND revoked_at IS NULL")
                .params(OffsetDateTime.now(clock), actor, id, org).update());
        if (changed == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND");
        }
        platform.audit(org, actor, "SUPPORT_ACCESS_REVOKED", id.toString());
        return grants();
    }

    /** For the gateway's context lookup: is there an active grant for this organization now? */
    public boolean active(UUID organizationId) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        return platform.run(() -> jdbc.sql("SELECT count(*) FROM support_grant WHERE organization_id = ? AND revoked_at IS NULL AND expires_at > ?")
                .params(organizationId, now).query(Long.class).single()) > 0;
    }

    private static UUID admin() {
        return UUID.fromString(TenantContextHolder.require().requireRole(TenantContext.ORG_ADMIN).organizationId());
    }

    private static String actor() {
        TenantContext c = TenantContextHolder.require();
        return Optional.of(c.email()).filter(e -> !e.isEmpty()).orElse(c.subject());
    }

    @RestController
    @RequestMapping("/api/platform/support-access")
    static class Controller {

        public record GrantInput(@Min(1) @Max(72) Integer hours) {
        }

        private final SupportAccess access;

        Controller(SupportAccess access) {
            this.access = access;
        }

        @Module(Module.NONE)
        @GetMapping
        public List<Grant> grants() {
            return access.grants();
        }

        @Module(Module.NONE)
        @PostMapping
        public List<Grant> grant(@Valid @RequestBody(required = false) GrantInput input) {
            return access.grant(input == null || input.hours() == null ? 24 : input.hours());
        }

        @Module(Module.NONE)
        @PostMapping("/{id}/revoke")
        public List<Grant> revoke(@PathVariable UUID id) {
            return access.revoke(id);
        }
    }
}
