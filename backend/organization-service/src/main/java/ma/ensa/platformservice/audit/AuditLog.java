package ma.ensa.platformservice.audit;

import ma.ensa.platformservice.billing.Platform;
import ma.ensa.platformservice.web.ApiException;
import ma.ensa.tiko.context.Module;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextHolder;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The audit log, read. The organization reads its own (ORG_ADMIN, Multi-sites only: module
 * AUDIT); the provider (SUPER_ADMIN, SUPPORT) reads the global log, filtered by organization,
 * actor, date and action code. Recording never depends on the plan: every plan writes the log.
 *
 * <p>No customer data inside: the platform only ever writes organization-level facts (codes,
 * staff, sites, invoices, plans); the e-mail outbox, which holds customer e-mail addresses, is
 * never read here.
 */
@Service
@Transactional(readOnly = true)
public class AuditLog {

    /** Monday to Sunday of Casablanca: the dates of the filter are local days. */
    static final ZoneId ZONE = ZoneId.of("Africa/Casablanca");
    static final int LIMIT = 500;
    static final Pattern CODE = Pattern.compile("[A-Z_]{1,48}");

    public record Entry(UUID id, OffsetDateTime at, UUID organizationId, String organizationName, String actor, String code, String detail) {
    }

    public record Filter(UUID organization, String actor, LocalDate from, LocalDate to, String code) {
    }

    private final JdbcClient jdbc;
    private final Platform platform;

    public AuditLog(JdbcClient jdbc, Platform platform) {
        this.jdbc = jdbc;
        this.platform = platform;
    }

    /** The caller's organization: row-level security keeps it to that organization in any case. */
    public List<Entry> own(Filter filter) {
        TenantContext caller = TenantContextHolder.require().requireRole(TenantContext.ORG_ADMIN);
        caller.requireModule(Module.AUDIT);
        return query(new Filter(UUID.fromString(caller.organizationId()), filter.actor(), filter.from(), filter.to(), filter.code()));
    }

    /** The provider: every organization, and the platform's own entries (no organization). */
    public List<Entry> global(Filter filter) {
        TenantContextHolder.require().requirePlatformRole(TenantContext.SUPER_ADMIN, TenantContext.SUPPORT);
        return platform.run(() -> query(filter));
    }

    private List<Entry> query(Filter f) {
        StringBuilder sql = new StringBuilder("""
                SELECT a.id, a.at, a.organization_id, o.name, a.actor, a.code, a.detail
                FROM audit_log a LEFT JOIN organization o ON o.id = a.organization_id WHERE true""");
        List<Object> params = new ArrayList<>();
        if (f.organization() != null) {
            sql.append(" AND a.organization_id = ?");
            params.add(f.organization());
        }
        if (f.actor() != null && !f.actor().isBlank()) {
            sql.append(" AND a.actor ILIKE ? ESCAPE '\\'");
            params.add("%" + f.actor().trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        }
        if (f.code() != null && !f.code().isBlank()) {
            if (!CODE.matcher(f.code()).matches()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT");
            }
            sql.append(" AND a.code = ?");
            params.add(f.code());
        }
        if (f.from() != null && f.to() != null && f.from().isAfter(f.to())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT");
        }
        if (f.from() != null) {
            sql.append(" AND a.at >= ?");
            params.add(f.from().atStartOfDay(ZONE).toOffsetDateTime());
        }
        if (f.to() != null) {
            sql.append(" AND a.at < ?");
            params.add(f.to().plusDays(1).atStartOfDay(ZONE).toOffsetDateTime());
        }
        sql.append(" ORDER BY a.at DESC, a.id LIMIT ").append(LIMIT);
        return jdbc.sql(sql.toString()).params(params)
                .query((rs, i) -> new Entry((UUID) rs.getObject(1), rs.getObject(2, OffsetDateTime.class), (UUID) rs.getObject(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7)))
                .list();
    }

    @RestController
    static class Controller {

        private final AuditLog audit;

        Controller(AuditLog audit) {
            this.audit = audit;
        }

        @Module(Module.AUDIT)
        @GetMapping("/api/platform/audit")
        List<Entry> own(@RequestParam(required = false) String actor, @RequestParam(required = false) String code,
                        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
            return audit.own(new Filter(null, actor, from, to, code));
        }

        @Module(Module.NONE)
        @GetMapping("/api/platform/admin/audit")
        List<Entry> global(@RequestParam(required = false) UUID organization, @RequestParam(required = false) String actor,
                           @RequestParam(required = false) String code,
                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
            return audit.global(new Filter(organization, actor, from, to, code));
        }
    }
}
