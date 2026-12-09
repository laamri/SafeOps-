package ma.ensa.platformservice;

import com.jayway.jsonpath.JsonPath;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextHolder;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The platform tables are guarded by forced row-level security, like every service. */
class RowSecurityTest extends PlatformIntegrationTest {

    @Autowired
    JdbcClient jdbc;

    @Test
    void everyTableWithOrganizationDataIsGuarded() throws Exception {
        List<String> unguarded = new ArrayList<>();
        List<String> guarded = new ArrayList<>();
        try (Connection c = PostgresSupport.superuser(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("""
                     SELECT c.relname, c.relrowsecurity AND c.relforcerowsecurity
                            AND EXISTS (SELECT 1 FROM pg_policy p WHERE p.polrelid = c.oid)
                     FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                     WHERE n.nspname = 'public' AND c.relkind = 'r'
                       AND (c.relname = 'organization' OR EXISTS (SELECT 1 FROM information_schema.columns col
                            WHERE col.table_schema = 'public' AND col.table_name = c.relname AND col.column_name = 'organization_id'))""")) {
            while (rs.next()) {
                (rs.getBoolean(2) ? guarded : unguarded).add(rs.getString(1));
            }
        }
        assertThat(unguarded).as("tables holding organization data without forced row-level security").isEmpty();
        assertThat(guarded).containsExactlyInAnyOrder("organization", "site", "membership", "membership_site",
                "email_verification", "signup_session", "email_outbox", "audit_log", "support_grant",
                "subscription", "invoice", "payment", "payment_invoice", "webhook_event", "status_history", "notification_log",
                "event_outbox", "email_notice_receipt", "organization_service_definition", "organization_counter",
                "organization_counter_service", "organization_agent_service", "organization_agent_counter",
                "tenant_domain", "staff_invitation", "citizen_membership");
    }

    @Test
    void anOrganizationIsInvisibleOutsideItself() throws Exception {
        String created = mvc.perform(post("/api/platform/signup").contentType(MediaType.APPLICATION_JSON).content(SignupTest.body("rls@example.com")))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID organizationId = UUID.fromString(JsonPath.read(created, "$.organizationId"));
        String sql = "SELECT count(*) FROM organization WHERE id = ?";

        assertThat(jdbc.sql(sql).param(organizationId).query(Long.class).single()).as("no caller").isZero();

        TenantContext other = new TenantContext("u", "", UUID.randomUUID().toString(), "ACTIVE", "ORG_ADMIN", List.of(), false);
        Long seenByOther = TenantContextHolder.runAs(other, "", () -> jdbc.sql(sql).param(organizationId).query(Long.class).single());
        assertThat(seenByOther).as("another organization").isZero();
        Long membershipsSeenByOther = TenantContextHolder.runAs(other, "",
                () -> jdbc.sql("SELECT count(*) FROM membership WHERE organization_id = ?").param(organizationId).query(Long.class).single());
        assertThat(membershipsSeenByOther).isZero();

        TenantContext inside = new TenantContext("u", "", organizationId.toString(), "PENDING_PAYMENT", "ORG_ADMIN", List.of(), false);
        Long seenInside = TenantContextHolder.runAs(inside, "", () -> jdbc.sql(sql).param(organizationId).query(Long.class).single());
        assertThat(seenInside).isEqualTo(1);

        String subject = identity.subjectsByEmail.get("rls@example.com");
        TenantContext self = new TenantContext(subject, "", "", "", "", List.of(), false);
        Long seenBySelf = TenantContextHolder.runAs(self, "",
                () -> jdbc.sql("SELECT count(*) FROM membership WHERE user_subject = ?").param(subject).query(Long.class).single());
        assertThat(seenBySelf).as("a user sees their own memberships").isEqualTo(1);
    }

    @Test
    void writingIntoAnotherOrganizationIsRefusedByTheDatabase() {
        TenantContext caller = new TenantContext("u", "", UUID.randomUUID().toString(), "ACTIVE", "ORG_ADMIN", List.of(), false);
        Throwable refused = org.assertj.core.api.Assertions.catchThrowable(() -> TenantContextHolder.runAs(caller, "", () ->
                jdbc.sql("INSERT INTO organization (id, name, type, plan_code, status, created_at) VALUES (?, 'x', 'clinic', 'PRO', 'PENDING_PAYMENT', now())")
                        .param(UUID.randomUUID()).update()));
        assertThat(refused).hasStackTraceContaining("violates row-level security policy");
    }
}
