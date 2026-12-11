package ma.ensa.platformservice;

import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextHolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/** Step 2B.1: the billing tables, and the rule "only the platform changes the status", held by the database. */
class BillingSchemaTest extends PlatformIntegrationTest {

    @Autowired
    JdbcClient jdbc;

    UUID org;
    TenantContext admin;
    static final TenantContext PLATFORM = new TenantContext("platform", "", "", "", "PLATFORM", List.of(), false);

    @BeforeEach
    void organization() throws Exception {
        org = UUID.randomUUID();
        admin = new TenantContext("admin", "", org.toString(), "ACTIVE", "ORG_ADMIN", List.of(), false);
        try (Connection c = PostgresSupport.superuser(); Statement s = c.createStatement()) {
            s.execute("INSERT INTO organization (id, name, type, plan_code, status, due_date, created_at) VALUES ('%s', 'Billing schema', 'clinic', 'PRO', 'ACTIVE', DATE '2026-12-01', now())".formatted(org));
            s.execute("INSERT INTO subscription (organization_id, provider, created_at) VALUES ('%s', 'FAKE', now())".formatted(org));
            s.execute(("INSERT INTO invoice (id, organization_id, number, kind, plan_code, period_start, period_end, amount_minor, due_date, status, issued_at)"
                    + " VALUES ('%s', '%s', 'T-%s', 'MONTHLY', 'PRO', DATE '2026-12-01', DATE '2026-12-31', 49900, DATE '2026-12-01', 'OPEN', now())")
                    .formatted(UUID.randomUUID(), org, UUID.randomUUID().toString().substring(0, 8)));
        }
    }

    Throwable as(TenantContext caller, String sql) {
        return catchThrowable(() -> TenantContextHolder.runAs(caller, "", () -> jdbc.sql(sql).update()));
    }

    @Test
    void anOrganizationMemberCannotChangeTheStatusPlanOrDueDate() {
        for (String change : List.of("status = 'SUSPENDED', suspension_reason = 'MANUAL'", "due_date = DATE '2027-06-01'",
                "plan_code = 'MULTI_SITES'", "pending_plan_code = 'ESSENTIEL', pending_plan_from = DATE '2026-12-01'", "selection_required = true")) {
            assertThat(as(admin, "UPDATE organization SET " + change + " WHERE id = '" + org + "'"))
                    .as(change).rootCause().hasMessageContaining("changed by the platform only");
        }
        // the name stays the organization's own business
        assertThat(as(admin, "UPDATE organization SET name = 'Renamed' WHERE id = '" + org + "'")).isNull();
        // the platform context may
        assertThat(as(PLATFORM, "UPDATE organization SET status = 'PAST_DUE' WHERE id = '" + org + "'")).isNull();
    }

    @Test
    void aNewOrganizationStartsPendingPayment() {
        UUID other = UUID.randomUUID();
        TenantContext creator = new TenantContext("x", "", other.toString(), "", "ORG_ADMIN", List.of(), false);
        assertThat(as(creator, "INSERT INTO organization (id, name, type, plan_code, status, created_at) VALUES ('" + other + "', 'x', 'clinic', 'PRO', 'ACTIVE', now())"))
                .rootCause().hasMessageContaining("starts PENDING_PAYMENT");
        assertThat(as(creator, "INSERT INTO organization (id, name, type, plan_code, status, created_at) VALUES ('" + other + "', 'x', 'clinic', 'PRO', 'PENDING_PAYMENT', now())"))
                .isNull();
    }

    @Test
    void membersReadTheirBillingButNeverWriteIt() {
        Long seen = TenantContextHolder.runAs(admin, "", () -> jdbc.sql("SELECT count(*) FROM invoice").query(Long.class).single());
        assertThat(seen).isEqualTo(1);
        TenantContext stranger = new TenantContext("s", "", UUID.randomUUID().toString(), "ACTIVE", "ORG_ADMIN", List.of(), false);
        assertThat(TenantContextHolder.runAs(stranger, "", () -> jdbc.sql("SELECT count(*) FROM invoice WHERE organization_id = ?").param(org).query(Long.class).single())).isZero();
        assertThat(TenantContextHolder.runAs(admin, "", () -> jdbc.sql("UPDATE invoice SET status = 'PAID', paid_at = now() WHERE organization_id = ?").param(org).update()))
                .as("no row is writable by a member").isZero();
        assertThat(as(admin, "INSERT INTO payment (id, organization_id, provider, status, created_at) VALUES ('" + UUID.randomUUID() + "', '" + org + "', 'FAKE', 'SUCCEEDED', now())"))
                .isNotNull();
        assertThat(TenantContextHolder.runAs(admin, "", () -> jdbc.sql("SELECT count(*) FROM webhook_event").query(Long.class).single())).isZero();
    }

    @Test
    void aProviderEventIsStoredOnce() {
        String id = "evt_" + UUID.randomUUID();
        String insert = "INSERT INTO webhook_event (event_id, provider, type, event_created_at, received_at, outcome) VALUES ('" + id + "', 'FAKE', 't', now(), now(), 'APPLIED')";
        assertThat(as(PLATFORM, insert)).isNull();
        assertThat(as(PLATFORM, insert)).rootCause().hasMessageContaining("duplicate key");
    }
}
