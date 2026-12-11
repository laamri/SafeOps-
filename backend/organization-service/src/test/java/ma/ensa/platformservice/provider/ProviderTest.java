package ma.ensa.platformservice.provider;

import com.jayway.jsonpath.JsonPath;
import ma.ensa.platformservice.PlatformIntegrationTest;
import ma.ensa.platformservice.PlatformTestConfiguration;
import ma.ensa.platformservice.PostgresSupport;
import ma.ensa.platformservice.billing.BillingFixture;
import ma.ensa.platformservice.billing.DailyJob;
import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Connection;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Step 2B.5: the first SUPER_ADMIN from a one-time command, and the provider API. */
class ProviderTest extends PlatformIntegrationTest {

    static final TenantContext SUPER_ADMIN = new TenantContext("super-subject", "boss@provider.test", "", "", "SUPER_ADMIN", List.of(), false);
    static final TenantContext SUPPORT = new TenantContext("support-subject", "help@provider.test", "", "", "SUPPORT", List.of(), false);

    @Autowired
    SuperAdminBootstrap bootstrap;
    @Autowired
    TransactionTemplate tx;
    @Autowired
    DailyJob job;

    final ContextSigner signer = new ContextSigner(KEY, Clock.systemUTC(), Duration.ofSeconds(30));

    RequestPostProcessor as(TenantContext caller) {
        return r -> {
            signer.sign(caller, r.getMethod(), r.getRequestURI()).forEach(r::addHeader);
            return r;
        };
    }

    SuperAdminBootstrap.Outcome create(String email, String name, String password) {
        SuperAdminBootstrap.Outcome outcome = tx.execute(st -> bootstrap.create(email, name, password));
        return outcome;
    }

    String list(TenantContext caller) throws Exception {
        return mvc.perform(get("/api/platform/admin/organizations").with(as(caller))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    // ---------------------------------------------------------------- bootstrap

    @Test
    void theFirstSuperAdminIsCreatedOnceFromTheEnvironmentWithNoDefaultPassword() throws Exception {
        try (Connection c = PostgresSupport.superuser(); Statement s = c.createStatement()) {
            s.execute("DELETE FROM platform_staff");
        }
        assertThat(create("boss@provider.test", "Boss", null)).isEqualTo(SuperAdminBootstrap.Outcome.MISSING_VALUES);
        assertThat(create("boss@provider.test", "Boss", "short")).isEqualTo(SuperAdminBootstrap.Outcome.MISSING_VALUES);
        assertThat(create("", "Boss", "a-long-enough-password")).isEqualTo(SuperAdminBootstrap.Outcome.MISSING_VALUES);
        assertThat(identity.subjectsByEmail).doesNotContainKey("boss@provider.test");

        assertThat(create("Boss@Provider.test", "Boss", "a-long-enough-password")).isEqualTo(SuperAdminBootstrap.Outcome.CREATED);
        String subject = identity.subjectsByEmail.get("boss@provider.test");
        assertThat(identity.verified).contains(subject);
        assertThat(create("other@provider.test", "Other", "another-long-password")).isEqualTo(SuperAdminBootstrap.Outcome.ALREADY_EXISTS);
        assertThat(identity.subjectsByEmail).doesNotContainKey("other@provider.test");

        // the gateway resolves the role from the platform: SUPER_ADMIN, no organization
        mvc.perform(get("/internal/context").param("subject", subject).with(as(TenantContext.service("api-gateway"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("SUPER_ADMIN"))
                .andExpect(jsonPath("$.organizationId").value(""))
                .andExpect(jsonPath("$.siteIds.length()").value(0));
    }

    // ---------------------------------------------------------------- the list

    @Test
    void theListGivesStatusPlanAndUsageCountersOnly() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        String json = list(SUPER_ADMIN);
        List<Object> mine = JsonPath.read(json, "$[?(@.id == '" + org.id + "')]");
        assertThat(mine).hasSize(1);
        assertThat(JsonPath.<Object>read(json, "$[?(@.id == '" + org.id + "')].usage.sites").toString()).isEqualTo("[2]");
        assertThat(JsonPath.<Object>read(json, "$[?(@.id == '" + org.id + "')].usage.activeStaff").toString()).as("staff counted like the plan limit: the 2 ORG_ADMINs are not").isEqualTo("[2]");
        assertThat(JsonPath.<Object>read(json, "$[?(@.id == '" + org.id + "')].status").toString()).contains("ACTIVE");
        // never a person: no staff e-mail, name or account id; no site name or address
        assertThat(json).doesNotContain("@org.test").doesNotContain("member ").doesNotContain("subject-")
                .doesNotContain("Maarif").doesNotContain("email").doesNotContain("customer");
        // SUPPORT reads the same list
        assertThat(list(SUPPORT)).contains(org.id.toString());
    }

    @Test
    void onlyTheProvidersStaffReachTheProviderApi() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        TenantContext orgAdmin = new TenantContext(org.youSubject, "", org.id.toString(), "ACTIVE", "ORG_ADMIN", List.of(), false);
        mvc.perform(get("/api/platform/admin/organizations").with(as(orgAdmin))).andExpect(status().isForbidden());
        mvc.perform(post("/api/platform/admin/organizations/" + org.id + "/suspend").with(as(orgAdmin))).andExpect(status().isForbidden());
        // SUPPORT reads, never changes
        mvc.perform(post("/api/platform/admin/organizations/" + org.id + "/suspend").with(as(SUPPORT))).andExpect(status().isForbidden());
        mvc.perform(post("/api/platform/admin/organizations/" + org.id + "/lift").with(as(SUPPORT))).andExpect(status().isForbidden());
        assertThat(org.status()).isEqualTo("ACTIVE");
    }

    @Test
    void providerStaffSeeNoOrganizationData() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        mvc.perform(get("/api/platform/staff").with(as(SUPER_ADMIN))).andExpect(status().isForbidden());
        mvc.perform(get("/api/platform/sites").with(as(SUPER_ADMIN))).andExpect(status().isForbidden());
        String me = mvc.perform(get("/api/platform/me").with(as(SUPER_ADMIN))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(me).doesNotContain(org.id.toString());
    }

    // ---------------------------------------------------------------- status actions

    @Test
    void suspendManuallyThenLiftFollowsWhatIsOwed() throws Exception {
        BillingFixture paid = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        mvc.perform(post("/api/platform/admin/organizations/" + paid.id + "/suspend").with(as(SUPER_ADMIN)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUSPENDED")).andExpect(jsonPath("$.suspensionReason").value("MANUAL"));
        mvc.perform(post("/api/platform/admin/organizations/" + paid.id + "/lift").with(as(SUPER_ADMIN)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"));
        assertThat(paid.value("SELECT actor FROM status_history WHERE organization_id = :org ORDER BY at DESC LIMIT 1")).isEqualTo("boss@provider.test");

        // owed for 1 day: back to PAST_DUE; owed past the grace: back to SUSPENDED/UNPAID
        BillingFixture late = BillingFixture.create("PRO", "SUSPENDED", "MANUAL", "2026-11-20");
        late.openInvoice("MONTHLY", "2026-11-20", "2026-11-30", "2026-11-20");
        mvc.perform(post("/api/platform/admin/organizations/" + late.id + "/lift").with(as(SUPER_ADMIN))).andExpect(jsonPath("$.status").value("PAST_DUE"));
        BillingFixture older = BillingFixture.create("PRO", "SUSPENDED", "MANUAL", "2026-11-01");
        older.openInvoice("MONTHLY", "2026-11-01", "2026-11-30", "2026-11-01");
        mvc.perform(post("/api/platform/admin/organizations/" + older.id + "/lift").with(as(SUPER_ADMIN)))
                .andExpect(jsonPath("$.status").value("SUSPENDED")).andExpect(jsonPath("$.suspensionReason").value("UNPAID"));

        // a cancelled organization cannot be suspended: 409, and the refusal is in the audit log
        BillingFixture cancelled = BillingFixture.create("PRO", "CANCELLED", null, "2026-11-01");
        mvc.perform(post("/api/platform/admin/organizations/" + cancelled.id + "/suspend").with(as(SUPER_ADMIN)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TRANSITION_REFUSED"));
        assertThat(cancelled.count("SELECT count(*) FROM audit_log WHERE organization_id = :org AND code = 'TRANSITION_REFUSED'")).isEqualTo(1);
        mvc.perform(post("/api/platform/admin/organizations/" + java.util.UUID.randomUUID() + "/suspend").with(as(SUPER_ADMIN))).andExpect(status().isNotFound());
    }

    @Test
    void extendingTheGraceDelaysTheSuspension() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "PAST_DUE", null, "2026-12-01");
        org.openInvoice("MONTHLY", "2026-12-01", "2026-12-31", "2026-12-01");
        PlatformTestConfiguration.CLOCK.setDay("2026-12-02");
        mvc.perform(post("/api/platform/admin/organizations/" + org.id + "/extend-grace").with(as(SUPER_ADMIN))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"until\":\"2026-12-06\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.graceUntil").value("2026-12-06"));
        job.run(LocalDate.parse("2026-12-04"), List.of(org.id));
        assertThat(org.status()).as("D+3 but the grace runs until the 6th").isEqualTo("PAST_DUE");
        job.run(LocalDate.parse("2026-12-07"), List.of(org.id));
        assertThat(org.status()).isEqualTo("SUSPENDED/UNPAID");
        // more grace brings an UNPAID suspension back to PAST_DUE
        PlatformTestConfiguration.CLOCK.setDay("2026-12-07");
        mvc.perform(post("/api/platform/admin/organizations/" + org.id + "/extend-grace").with(as(SUPER_ADMIN))
                .contentType(MediaType.APPLICATION_JSON).content("{\"until\":\"2026-12-10\"}")).andExpect(jsonPath("$.status").value("PAST_DUE"));
        // nothing to extend for an organization that pays on time; more than 30 days is refused
        BillingFixture fine = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        mvc.perform(post("/api/platform/admin/organizations/" + fine.id + "/extend-grace").with(as(SUPER_ADMIN))
                .contentType(MediaType.APPLICATION_JSON).content("{\"until\":\"2026-12-10\"}")).andExpect(status().isConflict());
        assertThat(fine.value("SELECT grace_until FROM subscription WHERE organization_id = :org")).isNull();
        mvc.perform(post("/api/platform/admin/organizations/" + org.id + "/extend-grace").with(as(SUPER_ADMIN))
                .contentType(MediaType.APPLICATION_JSON).content("{\"until\":\"2027-03-01\"}")).andExpect(status().isBadRequest());
    }
}
