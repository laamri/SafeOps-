package ma.ensa.platformservice;

import com.jayway.jsonpath.JsonPath;
import ma.ensa.platformservice.billing.BillingFixture;
import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Step 2C.6: the audit log. Every plan records it; the organization reads its own on Multi-sites
 * only (module AUDIT, ORG_ADMIN); the provider reads the global log filtered by organization,
 * actor, date and code. No customer data in any answer of the provider's API.
 */
class AuditLogTest extends PlatformIntegrationTest {

    static final List<String> MULTI = List.of("MANAGER_ROLE", "TICKET_TRANSFER", "BRANDING", "EXPORT", "REMINDERS", "FULL_STATS", "AUDIT");
    static final List<String> PRO = List.of("MANAGER_ROLE", "TICKET_TRANSFER", "BRANDING", "EXPORT", "REMINDERS", "FULL_STATS");

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping mappings;
    @Autowired
    ma.ensa.tiko.messaging.InMemoryMessageBus bus;
    @Autowired
    ma.ensa.tiko.messaging.OutboxRelay relay;

    final ContextSigner signer = new ContextSigner(KEY, Clock.systemUTC(), Duration.ofSeconds(30));

    RequestPostProcessor as(TenantContext caller) {
        return r -> {
            signer.sign(caller, r.getMethod(), r.getRequestURI()).forEach(r::addHeader);
            return r;
        };
    }

    static TenantContext admin(BillingFixture org, List<String> modules) {
        return new TenantContext(org.youSubject, "you@org.test", org.id.toString(), "ACTIVE", "ORG_ADMIN", List.of(), false, modules);
    }

    static TenantContext provider(String role) {
        return new TenantContext("provider-" + role, "", "", "", role, List.of(), false);
    }

    static void entry(BillingFixture org, String at, String actor, String code, String detail) throws Exception {
        org.sql("INSERT INTO audit_log (id, organization_id, at, actor, code, detail) VALUES (gen_random_uuid(), '" + org.id + "', TIMESTAMPTZ '"
                + at + "', '" + actor + "', '" + code + "', '" + detail + "')");
    }

    @Test
    void theOrganizationReadsItsOwnAuditOnMultiSitesOnly() throws Exception {
        BillingFixture multi = BillingFixture.create("MULTI_SITES", "ACTIVE", null, "2026-12-01");
        BillingFixture other = BillingFixture.create("MULTI_SITES", "ACTIVE", null, "2026-12-01");
        entry(multi, "2026-11-20 10:00:00+00", "you@org.test", "SITE_CREATED", "Centre");
        entry(other, "2026-11-20 10:00:00+00", "x@other.test", "SITE_CREATED", "Other site");
        String own = mvc.perform(get("/api/platform/audit").with(as(admin(multi, MULTI)))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<List<String>>read(own, "$[*].organizationId")).isNotEmpty().containsOnly(multi.id.toString());
        assertThat(own).doesNotContain(other.id.toString()).doesNotContain("Other site");

        // Pro and Essentiel: locked, by the server
        for (List<String> modules : List.of(PRO, List.<String>of())) {
            MvcResult locked = mvc.perform(get("/api/platform/audit").with(as(admin(multi, modules)))).andReturn();
            assertThat(locked.getResponse().getStatus()).isEqualTo(403);
            assertThat(locked.getResponse().getContentAsString()).contains("MODULE_LOCKED");
        }
        // a MANAGER does not read it, even on Multi-sites
        TenantContext manager = new TenantContext("subject-" + multi.manager, "", multi.id.toString(), "ACTIVE", "MANAGER",
                List.of(multi.siteCenter.toString()), false, MULTI);
        mvc.perform(get("/api/platform/audit").with(as(manager))).andExpect(status().isForbidden());
    }

    @Test
    void everyPlanRecordsAndTheProviderSeesIt() throws Exception {
        BillingFixture essentiel = BillingFixture.create("ESSENTIEL", "ACTIVE", null, "2026-12-01");
        mvc.perform(post("/api/platform/support-access").with(as(admin(essentiel, List.of()))).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk());
        String global = mvc.perform(get("/api/platform/admin/audit").param("organization", essentiel.id.toString()).with(as(provider("SUPER_ADMIN"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<List<String>>read(global, "$[*].code")).contains("SUPPORT_ACCESS_GRANTED");
    }

    @Test
    void theProviderFiltersByOrganizationActorDateAndCode() throws Exception {
        BillingFixture a = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        BillingFixture b = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        String tag = UUID.randomUUID().toString().substring(0, 8);
        entry(a, "2026-11-10 10:00:00+00", "alice-" + tag + "@a.test", "SITE_CREATED", "Centre");
        entry(a, "2026-11-15 10:00:00+00", "alice-" + tag + "@a.test", "STAFF_INVITED", "Karim (AGENT)");
        entry(a, "2026-11-15 23:30:00+00", "bob-" + tag + "@a.test", "SITE_UPDATED", "Centre"); // the 16th in Casablanca (UTC+1)
        entry(b, "2026-11-15 10:00:00+00", "alice-" + tag + "@b.test", "SITE_CREATED", "Nord");
        TenantContext support = provider("SUPPORT");
        String org = a.id.toString();
        assertThat(codes(Map.of("organization", org), support)).containsExactlyInAnyOrder("SITE_CREATED", "STAFF_INVITED", "SITE_UPDATED");
        assertThat(codes(Map.of("organization", org, "code", "SITE_CREATED"), support)).containsExactly("SITE_CREATED");
        assertThat(codes(Map.of("organization", org, "actor", "BOB-" + tag), support)).containsExactly("SITE_UPDATED");
        assertThat(codes(Map.of("organization", org, "from", "2026-11-15", "to", "2026-11-15"), support)).containsExactly("STAFF_INVITED");
        // without an organization: every organization (here only b's entry matches)
        String all = mvc.perform(get("/api/platform/admin/audit").param("actor", "alice-" + tag).param("code", "SITE_CREATED").param("from", "2026-11-15")
                .with(as(support))).andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<List<String>>read(all, "$[*].organizationId")).containsExactly(b.id.toString());
        // a code is a code; dates in order
        mvc.perform(get("/api/platform/admin/audit").param("code", "x' OR 1=1").with(as(support))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/platform/admin/audit").param("from", "2026-11-16").param("to", "2026-11-15").with(as(support))).andExpect(status().isBadRequest());
        // a member of an organization never reads the global log
        mvc.perform(get("/api/platform/admin/audit").with(as(admin(a, MULTI)))).andExpect(status().isForbidden());
    }

    List<String> codes(Map<String, String> params, TenantContext caller) throws Exception {
        var request = get("/api/platform/admin/audit");
        params.forEach(request::param);
        return JsonPath.read(mvc.perform(request.with(as(caller))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$[*].code");
    }

    /**
     * The only customer data the platform ever holds: customer e-mails waiting in the outbox (the
     * services' reminders). No GET of the provider's API (found by discovery, not from a list)
     * answers any of it, for SUPER_ADMIN or SUPPORT.
     */
    @Test
    void theProvidersApiNeverAnswersCustomerData() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        String canary = "canary-" + UUID.randomUUID();
        MessagingSupport.customerEmail(bus, relay, org.id, canary + "@client.test", "appointment.reminder",
                Map.of("name", canary, "when", "demain", "reason", canary));
        assertThat(org.count("SELECT count(*) FROM email_outbox WHERE organization_id = :org")).isEqualTo(1);
        List<String> endpoints = new ArrayList<>();
        for (Map.Entry<RequestMappingInfo, HandlerMethod> e : mappings.getHandlerMethods().entrySet()) {
            for (String pattern : e.getKey().getPathPatternsCondition().getPatternValues()) {
                if (pattern.startsWith("/api/platform/admin") && e.getKey().getMethodsCondition().getMethods().stream().anyMatch(m -> m.name().equals("GET"))) {
                    assertThat(pattern).as("a provider GET without a path variable").doesNotContain("{");
                    endpoints.add(pattern);
                }
            }
        }
        assertThat(endpoints).contains("/api/platform/admin/organizations", "/api/platform/admin/audit", "/api/platform/admin/payments-to-review");
        for (String role : List.of("SUPER_ADMIN", "SUPPORT")) {
            for (String endpoint : endpoints) {
                MvcResult result = mvc.perform(get(endpoint).with(as(provider(role)))).andReturn();
                assertThat(result.getResponse().getStatus()).as(role + " " + endpoint).isEqualTo(200);
                assertThat(result.getResponse().getContentAsString()).as(role + " " + endpoint).doesNotContain(canary).doesNotContain("@client.test");
            }
        }
    }
}
