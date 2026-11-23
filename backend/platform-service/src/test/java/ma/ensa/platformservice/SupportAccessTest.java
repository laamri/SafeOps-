package ma.ensa.platformservice;

import com.jayway.jsonpath.JsonPath;
import ma.ensa.platformservice.billing.BillingFixture;
import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.sql.Connection;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Step 2C.5: support access. Without a grant from the organization's ORG_ADMIN, the provider's
 * staff get no organization at all; with one, they read (SUPPORT, read-only) and every use is in
 * the organization's audit log; after expiry or revocation, access stops.
 */
class SupportAccessTest extends PlatformIntegrationTest {

    static final String BOSS = "boss-" + UUID.randomUUID();

    final ContextSigner signer = new ContextSigner(KEY, Clock.systemUTC(), Duration.ofSeconds(30));
    BillingFixture org;

    RequestPostProcessor as(TenantContext caller) {
        return r -> {
            signer.sign(caller, r.getMethod(), r.getRequestURI()).forEach(r::addHeader);
            return r;
        };
    }

    @BeforeEach
    void provider() throws Exception {
        org = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        try (Connection c = PostgresSupport.superuser(); Statement s = c.createStatement()) {
            s.execute("INSERT INTO platform_staff (subject, email, display_name, role, created_at) VALUES ('" + BOSS + "', '" + BOSS + "@provider.test', 'Boss', 'SUPER_ADMIN', now()) ON CONFLICT DO NOTHING");
        }
    }

    /** What the gateway asks for a provider who chose this organization. */
    MockHttpServletRequestBuilder askAsProvider(String path) {
        return get("/internal/context").param("subject", BOSS).param("organization", org.id.toString()).param("method", "GET").param("path", path)
                .with(as(TenantContext.service("api-gateway")));
    }

    TenantContext admin() {
        return new TenantContext(org.youSubject, "you@org.test", org.id.toString(), "ACTIVE", "ORG_ADMIN", List.of(), false);
    }

    long uses() throws Exception {
        return org.count("SELECT count(*) FROM audit_log WHERE organization_id = :org AND code = 'SUPPORT_ACCESS_USED'");
    }

    @Test
    void withoutAGrantTheProviderGetsNoOrganization() throws Exception {
        mvc.perform(askAsProvider("/api/queues?siteId=x")).andExpect(jsonPath("$.organizationId").value(""))
                .andExpect(jsonPath("$.role").value("SUPER_ADMIN")).andExpect(jsonPath("$.siteIds.length()").value(0));
        assertThat(uses()).isZero();
    }

    @Test
    void grantedUsedAuditedThenExpired() throws Exception {
        mvc.perform(post("/api/platform/support-access").with(as(admin())).contentType(MediaType.APPLICATION_JSON).content("{\"hours\":24}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].active").value(true));
        String ctx = mvc.perform(askAsProvider("/api/queues?siteId=" + org.siteCenter)).andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<String>read(ctx, "$.organizationId")).isEqualTo(org.id.toString());
        assertThat(JsonPath.<String>read(ctx, "$.role")).as("whatever the provider's own role").isEqualTo("SUPPORT");
        assertThat(JsonPath.<Boolean>read(ctx, "$.readOnly")).isTrue();
        assertThat(JsonPath.<List<String>>read(ctx, "$.siteIds")).hasSize(2);
        // every use is in the organization's audit log, which the organization sees
        assertThat(uses()).isEqualTo(1);
        assertThat(org.value("SELECT detail FROM audit_log WHERE organization_id = :org AND code = 'SUPPORT_ACCESS_USED'")).as("the path, never the query").isEqualTo("GET /api/queues");
        assertThat(org.value("SELECT actor FROM audit_log WHERE organization_id = :org AND code = 'SUPPORT_ACCESS_USED'")).asString().contains(BOSS);
        mvc.perform(get("/api/platform/support-access").with(as(admin()))).andExpect(jsonPath("$[0].uses").value(1));

        // with that context, SUPPORT reads the organization and writes nothing
        TenantContext support = new TenantContext(BOSS, "", org.id.toString(), "ACTIVE", "SUPPORT", List.of(org.siteCenter.toString(), org.siteMaarif.toString()), true);
        mvc.perform(get("/api/platform/staff").with(as(support))).andExpect(status().isOk());
        mvc.perform(put("/api/platform/staff/" + org.agent + "/active").with(as(support)).contentType(MediaType.APPLICATION_JSON).content("{\"active\":false}"))
                .andExpect(status().isForbidden());

        // 25 hours later: over
        PlatformTestConfiguration.CLOCK.set(PlatformTestConfiguration.NOW.plus(Duration.ofHours(25)));
        mvc.perform(askAsProvider("/api/queues")).andExpect(jsonPath("$.organizationId").value(""));
        assertThat(uses()).isEqualTo(1);
    }

    @Test
    void revokedAccessStopsAtOnce() throws Exception {
        String grants = mvc.perform(post("/api/platform/support-access").with(as(admin())).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(grants, "$[0].id");
        assertThat(JsonPath.<String>read(grants, "$[0].expiresAt")).startsWith("2026-11-22T"); // 24 hours by default (NOW = 21st 10:00Z)
        mvc.perform(askAsProvider("/api/x")).andExpect(jsonPath("$.organizationId").value(org.id.toString()));
        // the provider's console shows which organizations it may open, and until when
        TenantContext boss = new TenantContext(BOSS, "", "", "", "SUPER_ADMIN", List.of(), false);
        String list = mvc.perform(get("/api/platform/admin/organizations").with(as(boss))).andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<List<String>>read(list, "$[?(@.id == '" + org.id + "')].supportAccessUntil")).singleElement().asString().startsWith("2026-11-22T");
        mvc.perform(post("/api/platform/support-access/" + id + "/revoke").with(as(admin()))).andExpect(jsonPath("$[0].active").value(false));
        mvc.perform(askAsProvider("/api/x")).andExpect(jsonPath("$.organizationId").value(""));
        list = mvc.perform(get("/api/platform/admin/organizations").with(as(boss))).andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<List<Object>>read(list, "$[?(@.id == '" + org.id + "')].supportAccessUntil")).containsExactly((Object) null);
        assertThat(org.count("SELECT count(*) FROM audit_log WHERE organization_id = :org AND code IN ('SUPPORT_ACCESS_GRANTED', 'SUPPORT_ACCESS_REVOKED')")).isEqualTo(2);
    }

    @Test
    void onlyTheOrgAdminGrantsAndAtMost72Hours() throws Exception {
        TenantContext manager = new TenantContext("subject-" + org.manager, "", org.id.toString(), "ACTIVE", "MANAGER", List.of(org.siteCenter.toString()), false);
        mvc.perform(post("/api/platform/support-access").with(as(manager)).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/platform/support-access").with(as(admin())).contentType(MediaType.APPLICATION_JSON).content("{\"hours\":100}"))
                .andExpect(status().isBadRequest());
        // a grant of another organization opens nothing here
        BillingFixture other = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        TenantContext otherAdmin = new TenantContext(other.youSubject, "", other.id.toString(), "ACTIVE", "ORG_ADMIN", List.of(), false);
        mvc.perform(post("/api/platform/support-access").with(as(otherAdmin)).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isOk());
        mvc.perform(askAsProvider("/api/x")).andExpect(jsonPath("$.organizationId").value(""));
    }
}
