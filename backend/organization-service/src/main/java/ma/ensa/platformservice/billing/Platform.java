package ma.ensa.platformservice.billing;

import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantDatabase;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The platform acting as itself (billing, daily job, provider API): the PLATFORM database context,
 * the only one in which an organization's status, plan or due date may change (V3 trigger).
 * The gateway never produces this context; only code of this service sets it, after its own checks.
 */
@Component
public class Platform {

    public static final TenantContext CONTEXT = new TenantContext("platform", "", "", "", "PLATFORM", List.of(), false);

    private final TenantDatabase tenants;
    private final JdbcClient jdbc;
    private final Clock clock;

    public Platform(TenantDatabase tenants, JdbcClient jdbc, Clock clock) {
        this.tenants = tenants;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public <T> T run(Supplier<T> work) {
        return tenants.as(CONTEXT, "", work);
    }

    public void run(Runnable work) {
        tenants.as(CONTEXT, "", () -> {
            work.run();
            return null;
        });
    }

    /** An audit line: a stable CODE, the actor, the organization (null for a platform-level line), details. */
    public void audit(UUID organizationId, String actor, String code, String detail) {
        run(() -> jdbc.sql("INSERT INTO audit_log (id, organization_id, at, actor, code, detail) VALUES (?, ?, ?, ?, ?, ?)")
                .params(UUID.randomUUID(), organizationId, OffsetDateTime.now(clock), actor, code, detail == null ? "" : detail)
                .update());
    }
}
