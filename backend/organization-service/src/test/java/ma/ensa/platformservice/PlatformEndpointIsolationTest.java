package ma.ensa.platformservice;

import ma.ensa.platformservice.signup.Tokens;
import ma.ensa.tiko.context.ContextHeaders;
import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;

import static java.util.Map.entry;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Every endpoint of platform-service, discovered from Spring itself, is classified and attacked:
 * <ul>
 *     <li>TENANT endpoints: an ORG_ADMIN of A against B, and a MANAGER / AGENT of site A1 against
 *     site A2. Refused (400/403/404) or nothing of the victim in the answer, and the victim's rows
 *     unchanged. The same calls on the caller's own data work.</li>
 *     <li>SIGNUP endpoints (no account yet, X-Signup-Token): A's token never opens B's signup.</li>
 *     <li>SERVICE endpoints: refused to a member, even correctly signed.</li>
 *     <li>PUBLIC endpoints: hold no organization data (plans) or create a new organization (signup).</li>
 *     <li>Every non-public endpoint refuses forged X-Auth-* headers (401).</li>
 * </ul>
 * A new endpoint without a classification here fails the build.
 */
class PlatformEndpointIsolationTest extends PlatformIntegrationTest {

    /**
     * Public: reference data, a new signup, the e-mail token, and the payment provider's events
     * (protected by the provider's signature, see WebhookTest) and the fake provider's page
     * (protected by its unguessable session reference).
     */
    static final Set<String> PUBLIC = Set.of("GET /api/public/organizations/{slug}", "GET /api/platform/plans", "POST /api/platform/signup", "POST /api/platform/signup/verify",
            "POST /api/platform/webhooks/{provider}", "POST /api/platform/payments/fake/complete");
    static final Set<String> SERVICE = Set.of("GET /internal/context", "GET /internal/organizations/{organizationId}/standing",
            "POST /internal/organizations/{organizationId}/emails", "GET /internal/organizations/{organization}/queue-policies/{queueId}",
            // queue-service and appointment-service (desks, capacity), the gateway (host, citizen enrolment),
            // onboarding-service (workspace) and the edge controller (custom domain)
            "GET /internal/organizations/{organization}/agent-stations", "GET /internal/organizations/{organization}/booking-capacity",
            "GET /internal/tenant/resolve", "POST /internal/citizen-membership", "POST /internal/onboarding/{organization}/workspace",
            "POST /internal/tenant/domain-activated");

    /**
     * The signed-in account before it acts for an organization: its own memberships, and the
     * acceptance of an invitation addressed to it (single use, see scripts/e2e/scenario.py, section 2).
     */
    static final Set<String> IDENTITY = Set.of("GET /api/platform/access", "POST /api/platform/invitations/accept");

    /** The ORG_ADMIN's settings of their own organization (no id of another organization can be named). */
    static final Map<String, java.util.function.Supplier<MockHttpServletRequestBuilder>> ADMIN_SETTINGS = Map.ofEntries(
            entry("GET /api/platform/workspace/domain", () -> get("/api/platform/workspace/domain")),
            entry("PUT /api/platform/workspace/domain", () -> put("/api/platform/workspace/domain").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"host\":\"rdv.example.test\"}")),
            entry("POST /api/platform/workspace/domain/verify", () -> post("/api/platform/workspace/domain/verify")),
            entry("DELETE /api/platform/workspace/domain", () -> delete("/api/platform/workspace/domain")),
            entry("GET /api/platform/workspace/address", () -> get("/api/platform/workspace/address")),
            entry("PUT /api/platform/workspace/address", () -> put("/api/platform/workspace/address").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"handle\":\"taken-by-attack\"}")),
            entry("POST /api/platform/workspace/invitations", () -> post("/api/platform/workspace/invitations").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"name\":\"X\",\"email\":\"x@attack.test\",\"role\":\"AGENT\",\"siteIds\":[]}")),
            entry("POST /api/platform/workspace/provision", () -> post("/api/platform/workspace/provision")),
            entry("POST /api/platform/workspace/services/{id}/queue", () -> post("/api/platform/workspace/services/" + UUID.randomUUID() + "/queue")),
            entry("PUT /api/platform/workspace/counter-links", () -> put("/api/platform/workspace/counter-links").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"changes\":[]}")),
            entry("PUT /api/platform/workspace/resource-hours/{kind}/{id}", () -> put("/api/platform/workspace/resource-hours/services/" + UUID.randomUUID())
                    .contentType(MediaType.APPLICATION_JSON).content("{\"opensAt\":\"09:00\",\"closesAt\":\"10:00\"}")));

    /** The provider's API: SUPER_ADMIN / SUPPORT only, never a member of an organization (ProviderTest covers it in depth). */
    static final Map<String, Function<Org, MockHttpServletRequestBuilder>> PROVIDER_CASES = Map.ofEntries(
            entry("GET /api/platform/admin/organizations", o -> get("/api/platform/admin/organizations")),
            entry("POST /api/platform/admin/organizations/{id}/suspend", o -> post("/api/platform/admin/organizations/" + o.id() + "/suspend")),
            entry("POST /api/platform/admin/organizations/{id}/lift", o -> post("/api/platform/admin/organizations/" + o.id() + "/lift")),
            entry("GET /api/platform/admin/payments-to-review", o -> get("/api/platform/admin/payments-to-review")),
            entry("GET /api/platform/admin/audit", o -> get("/api/platform/admin/audit").param("organization", o.id().toString())),
            entry("POST /api/platform/admin/payments-to-review/{eventId}/resolve", o -> post("/api/platform/admin/payments-to-review/evt_x/resolve")),
            entry("POST /api/platform/admin/organizations/{id}/extend-grace", o -> post("/api/platform/admin/organizations/" + o.id() + "/extend-grace")
                    .contentType(MediaType.APPLICATION_JSON).content("{\"until\":\"2026-11-25\"}")));

    /** One organization: two sites, an admin, a manager and an agent of site 1, an agent of site 2, a signup session. */
    record Org(UUID id, String name, UUID site1, UUID site2, UUID admin, UUID manager1, UUID agent1, UUID agent2, UUID signup, String token) {
        static Org create(String tag) {
            return new Org(UUID.randomUUID(), "organization-" + tag, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                    UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), Tokens.newToken());
        }

        String subject(UUID member) {
            return "subject-" + member;
        }

        TenantContext as(UUID member, String role, UUID... sites) {
            return new TenantContext(subject(member), member + "@" + name + ".test", id.toString(), "ACTIVE", role,
                    java.util.Arrays.stream(sites).map(UUID::toString).toList(), false,
                    List.of("MANAGER_ROLE", "TICKET_TRANSFER", "BRANDING", "EXPORT", "REMINDERS", "FULL_STATS", "AUDIT"));
        }

        TenantContext adminContext() {
            return as(admin, "ORG_ADMIN", site1, site2);
        }
    }

    static Org A;
    static Org B;

    /** A target is the organization and the site the request aims at. */
    record Target(Org org, UUID site, UUID member) {
    }

    static String siteBody(String name) {
        return "{\"name\":\"" + name + "\",\"city\":\"Rabat\",\"address\":\"1 rue X\",\"opensAt\":\"08:00\",\"closesAt\":\"18:00\"}";
    }

    /** One request per non-public endpoint. Add one when you add an endpoint. */
    static final Map<String, Function<Target, MockHttpServletRequestBuilder>> TENANT_CASES = Map.ofEntries(
            entry("GET /api/platform/me", t -> get("/api/platform/me")),
            entry("GET /api/platform/workspace", t -> get("/api/platform/workspace")),
            entry("PUT /api/platform/workspace", t -> put("/api/platform/workspace").contentType(MediaType.APPLICATION_JSON)
                    .content("""
                            {"name":"Workspace A","logoUrl":"","color":"#1fa38a","contactEmail":"desk@example.test",
                             "contactPhone":"","address":"","opensAt":"09:00","closesAt":"17:00"}
                            """)),
            entry("GET /api/platform/workspace/arrival-code", t -> get("/api/platform/workspace/arrival-code")),
            entry("GET /api/platform/workspace/onboarding", t -> get("/api/platform/workspace/onboarding")),
            entry("PUT /api/platform/workspace/onboarding", t -> put("/api/platform/workspace/onboarding")
                    .contentType(MediaType.APPLICATION_JSON).content("{\"step\":1}")),
            entry("GET /api/platform/sites", t -> get("/api/platform/sites")),
            entry("POST /api/platform/sites", t -> post("/api/platform/sites").contentType(MediaType.APPLICATION_JSON).content(siteBody("New site"))),
            entry("PUT /api/platform/sites/{id}", t -> put("/api/platform/sites/" + t.site()).contentType(MediaType.APPLICATION_JSON).content(siteBody("Renamed"))),
            entry("GET /api/platform/staff", t -> get("/api/platform/staff")),
            entry("POST /api/platform/staff", t -> post("/api/platform/staff").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"name\":\"New Agent\",\"email\":\"" + UUID.randomUUID() + "@new.test\",\"role\":\"AGENT\",\"siteIds\":[\"" + t.site() + "\"]}")),
            entry("PUT /api/platform/staff/{id}/active", t -> put("/api/platform/staff/" + t.member() + "/active")
                    .contentType(MediaType.APPLICATION_JSON).content("{\"active\":false}")),
            entry("PUT /api/platform/staff/{id}/role", t -> put("/api/platform/staff/" + t.member() + "/role")
                    .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"AGENT\",\"siteIds\":[\"" + t.site() + "\"]}")),
            entry("DELETE /api/platform/staff/{id}", t -> delete("/api/platform/staff/" + t.member())),
            entry("GET /api/platform/export/full", t -> get("/api/platform/export/full")),
            entry("GET /api/platform/audit", t -> get("/api/platform/audit")),
            entry("GET /api/platform/support-access", t -> get("/api/platform/support-access")),
            entry("POST /api/platform/support-access", t -> post("/api/platform/support-access").contentType(MediaType.APPLICATION_JSON).content("{\"hours\":2}")),
            entry("POST /api/platform/support-access/{id}/revoke", t -> post("/api/platform/support-access/" + t.site() + "/revoke")),
            // billing: always the CALLER's organization (no id in the path); ids of another organization in a body are ignored
            entry("GET /api/platform/billing", t -> get("/api/platform/billing")),
            entry("POST /api/platform/billing/checkout", t -> post("/api/platform/billing/checkout")),
            entry("GET /api/platform/billing/plan-change", t -> get("/api/platform/billing/plan-change").param("plan", "PRO")),
            entry("POST /api/platform/billing/plan-change", t -> post("/api/platform/billing/plan-change")
                    .contentType(MediaType.APPLICATION_JSON).content("{\"plan\":\"PRO\"}")),
            entry("POST /api/platform/billing/cancellation", t -> post("/api/platform/billing/cancellation")
                    .contentType(MediaType.APPLICATION_JSON).content("{\"cancel\":true}")),
            entry("GET /api/platform/billing/downgrade-choice", t -> get("/api/platform/billing/downgrade-choice")),
            entry("POST /api/platform/billing/downgrade-choice", t -> post("/api/platform/billing/downgrade-choice")
                    .contentType(MediaType.APPLICATION_JSON).content("{\"siteIds\":[\"" + t.site() + "\"],\"staffIds\":[\"" + t.member() + "\"]}")));

    /** Billing endpoints that reach the caller's own organization whatever the target: a success is about the caller only. */
    static final Set<String> CALLERS_OWN = Set.of("GET /api/platform/audit", "GET /api/platform/support-access", "POST /api/platform/support-access", "GET /api/platform/export/full", "GET /api/platform/billing", "POST /api/platform/billing/checkout", "GET /api/platform/billing/plan-change",
            "POST /api/platform/billing/plan-change", "POST /api/platform/billing/cancellation", "GET /api/platform/billing/downgrade-choice");

    static final Map<String, Function<Org, MockHttpServletRequestBuilder>> SIGNUP_CASES = Map.of(
            "GET /api/platform/signup/{signupId}", o -> get("/api/platform/signup/" + o.signup()),
            "GET /api/platform/signup/{signupId}/emails", o -> get("/api/platform/signup/" + o.signup() + "/emails"),
            "POST /api/platform/signup/{signupId}/checkout", o -> post("/api/platform/signup/" + o.signup() + "/checkout"));

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping mappings;

    final ContextSigner signer = new ContextSigner(KEY, Clock.systemUTC(), Duration.ofSeconds(30));

    @BeforeEach
    void data() throws Exception {
        resetData();
    }

    // ---------------------------------------------------------------- the tests

    @Test
    void everyEndpointIsClassified() {
        Set<String> classified = new TreeSet<>(PUBLIC);
        classified.addAll(SERVICE);
        classified.addAll(TENANT_CASES.keySet());
        classified.addAll(Set.of("GET /api/platform/workspace/services", "POST /api/platform/workspace/services",
                "PUT /api/platform/workspace/services/{id}", "DELETE /api/platform/workspace/services/{id}",
                "GET /api/platform/workspace/counters", "POST /api/platform/workspace/counters",
                "PUT /api/platform/workspace/counters/{id}", "DELETE /api/platform/workspace/counters/{id}",
                "GET /api/platform/workspace/agents", "PUT /api/platform/workspace/agents/{id}/assignments"));
        classified.add("GET /api/platform/workspace/counter-stations");
        classified.addAll(IDENTITY);
        classified.addAll(ADMIN_SETTINGS.keySet());
        classified.addAll(SIGNUP_CASES.keySet());
        classified.addAll(PROVIDER_CASES.keySet());
        assertThat(endpoints()).as("endpoints of platform-service vs the classification in this test")
                .containsExactlyInAnyOrderElementsOf(classified);
    }

    @Test
    void aWorkspaceAdminCanManageOnlyTheirResources() throws Exception {
        String path = "/api/platform/workspace";
        String service = """
                {"code":"CIVIL","name":"Etat civil","description":"","prefix":"EC","durationMinutes":15,
                 "appointmentEnabled":true,"walkInEnabled":true,"active":true}
                """;
        var created = mvc.perform(post(path + "/services").contentType(MediaType.APPLICATION_JSON).content(service)
                .with(signedAs(A.adminContext()))).andReturn().getResponse();
        assertThat(created.getStatus()).isEqualTo(201);
        String id = com.jayway.jsonpath.JsonPath.read(created.getContentAsString(), "$.id");
        assertThat(mvc.perform(get(path + "/services").with(signedAs(B.adminContext())))
                .andReturn().getResponse().getContentAsString()).doesNotContain(id);
        assertThat(mvc.perform(put(path + "/services/" + id).contentType(MediaType.APPLICATION_JSON).content(service)
                .with(signedAs(B.adminContext()))).andReturn().getResponse().getStatus()).isEqualTo(404);
        String counter = """
                {"code":"G1","name":"Guichet 1","active":true,"maintenance":false,"serviceIds":["%s"]}
                """.formatted(id);
        assertThat(mvc.perform(post(path + "/counters").contentType(MediaType.APPLICATION_JSON).content(counter)
                .with(signedAs(B.adminContext()))).andReturn().getResponse().getStatus()).isEqualTo(404);
        var createdCounter = mvc.perform(post(path + "/counters").contentType(MediaType.APPLICATION_JSON).content(counter)
                .with(signedAs(A.adminContext()))).andReturn().getResponse();
        assertThat(createdCounter.getStatus()).as(createdCounter.getContentAsString()).isEqualTo(201);
        String counterId = com.jayway.jsonpath.JsonPath.read(createdCounter.getContentAsString(), "$.id");
        assertThat(mvc.perform(get(path + "/counter-stations").with(signedAs(B.adminContext())))
                .andReturn().getResponse().getContentAsString()).as("B's counter stations").doesNotContain(counterId);
        String assignments = """
                {"serviceIds":["%s"],"counterIds":["%s"]}
                """.formatted(id, counterId);
        assertThat(mvc.perform(put(path + "/agents/" + A.agent1() + "/assignments")
                        .contentType(MediaType.APPLICATION_JSON).content(assignments).with(signedAs(A.adminContext())))
                .andReturn().getResponse().getStatus()).isEqualTo(200);
        assertThat(mvc.perform(delete(path + "/services/" + id).with(signedAs(A.adminContext())))
                .andReturn().getResponse().getStatus()).isEqualTo(204);
        assertThat(mvc.perform(get(path + "/services").with(signedAs(A.adminContext())))
                .andReturn().getResponse().getContentAsString()).contains("\"active\":false");
    }

    @Test
    void onlyTheAdminChangesTheOrganizationsSettingsAndOnlyItsOwn() throws Exception {
        String before = snapshot(A);
        for (TenantContext notAdmin : List.of(A.as(A.manager1(), "MANAGER", A.site1()), A.as(A.agent1(), "AGENT", A.site1()))) {
            for (var endpoint : ADMIN_SETTINGS.entrySet()) {
                MvcResult result = mvc.perform(endpoint.getValue().get().with(signedAs(notAdmin))).andReturn();
                assertThat(result.getResponse().getStatus()).as(notAdmin.role() + " " + endpoint.getKey()).isEqualTo(403);
            }
        }
        assertThat(snapshot(A)).isEqualTo(before);
        // B's admin reads B's address and domain, never A's
        String handleOfA = String.valueOf(SignupTest.single("SELECT handle FROM organization WHERE id = ?", A.id()));
        for (String read : List.of("GET /api/platform/workspace/address", "GET /api/platform/workspace/domain")) {
            String body = mvc.perform(ADMIN_SETTINGS.get(read).get().with(signedAs(B.adminContext()))).andReturn().getResponse().getContentAsString();
            assertThat(body).as(read).doesNotContain(handleOfA).doesNotContain(A.id().toString());
        }
    }

    @Test
    void anOrganizationNeverReachesTheDataOfAnother() throws Exception {
        String before = snapshot(B);
        for (String endpoint : TENANT_CASES.keySet()) {
            resetData();
            MvcResult result = mvc.perform(TENANT_CASES.get(endpoint).apply(new Target(B, B.site1(), B.agent1()))
                    .with(signedAs(A.adminContext()))).andReturn();
            assertNothingOf(B, endpoint, result);
            assertThat(snapshot(B)).as(endpoint + " left organization B untouched").isEqualTo(before);
        }
    }

    @Test
    void staffOfOneSiteNeverReachesAnotherSite() throws Exception {
        for (TenantContext caller : List.of(A.as(A.manager1(), "MANAGER", A.site1()), A.as(A.agent1(), "AGENT", A.site1()))) {
            for (String endpoint : TENANT_CASES.keySet()) {
                resetData();
                String before = snapshot(A);
                MvcResult result = mvc.perform(TENANT_CASES.get(endpoint).apply(new Target(A, A.site2(), A.agent2()))
                        .with(signedAs(caller))).andReturn();
                String what = caller.role() + " " + endpoint;
                int status = result.getResponse().getStatus();
                String body = result.getResponse().getContentAsString();
                if (status == 200) {
                    assertThat(result.getRequest().getMethod()).as(what + " may only read").isEqualTo("GET");
                    // what lives on site 2 only (the site, its agent) never shows
                    assertThat(body).as(what).doesNotContain(A.site2().toString()).doesNotContain(A.agent2().toString());
                } else {
                    assertThat(status).as(what + " answered " + status + " " + body).isIn(400, 403, 404);
                }
                assertThat(snapshot(A)).as(what + " changed nothing").isEqualTo(before);
            }
        }
    }

    @Test
    void theSameCallsWorkOnTheCallersOwnData() throws Exception {
        for (String endpoint : TENANT_CASES.keySet()) {
            resetData();
            MvcResult result = mvc.perform(TENANT_CASES.get(endpoint).apply(new Target(A, A.site1(), A.agent1()))
                    .with(signedAs(A.adminContext()))).andReturn();
            String body = result.getResponse().getContentAsString();
            if (endpoint.equals("POST /api/platform/billing/checkout")) {
                // reached A's billing and refused by the rule: A owes nothing
                assertThat(body).as(endpoint).contains("NOTHING_TO_PAY");
            } else if (endpoint.equals("POST /api/platform/support-access/{id}/revoke")) {
                // reached A's grants: there is no grant with that id
                assertThat(result.getResponse().getStatus()).as(endpoint).isEqualTo(404);
            } else if (endpoint.equals("POST /api/platform/billing/downgrade-choice")) {
                // reached A's choice and refused by the rule: the admin must stay active
                assertThat(body).as(endpoint).contains("INVALID");
            } else {
                assertThat(result.getResponse().getStatus()).as(endpoint + " on its own data: " + body).isIn(200, 201);
            }
        }
        for (String endpoint : SIGNUP_CASES.keySet()) {
            resetData();
            MvcResult result = mvc.perform(SIGNUP_CASES.get(endpoint).apply(A).header("X-Signup-Token", A.token())).andReturn();
            if (endpoint.endsWith("/checkout")) {
                // reached the signup and refused by the business rule: the organization is already active
                assertThat(result.getResponse().getContentAsString()).as(endpoint).contains("NOT_PENDING_PAYMENT");
            } else {
                assertThat(result.getResponse().getStatus()).as(endpoint).isEqualTo(200);
            }
        }
    }

    @Test
    void aSignupTokenNeverOpensAnotherSignup() throws Exception {
        String before = snapshot(B);
        for (String endpoint : SIGNUP_CASES.keySet()) {
            resetData();
            for (String token : List.of(A.token(), "made-up")) {
                MvcResult result = mvc.perform(SIGNUP_CASES.get(endpoint).apply(B).header("X-Signup-Token", token)).andReturn();
                assertThat(result.getResponse().getStatus()).as(endpoint).isEqualTo(404);
                assertThat(result.getResponse().getContentAsString()).doesNotContain(B.name());
            }
            assertThat(snapshot(B)).as(endpoint).isEqualTo(before);
        }
    }

    @Test
    void providerEndpointsRefuseEveryMemberOfAnOrganization() throws Exception {
        String before = snapshot(B);
        for (TenantContext member : List.of(A.adminContext(), A.as(A.manager1(), "MANAGER", A.site1()), A.as(A.agent1(), "AGENT", A.site1()))) {
            for (String endpoint : PROVIDER_CASES.keySet()) {
                MvcResult result = mvc.perform(PROVIDER_CASES.get(endpoint).apply(B).with(signedAs(member))).andReturn();
                assertThat(result.getResponse().getStatus()).as(member.role() + " " + endpoint).isEqualTo(403);
                assertThat(result.getResponse().getContentAsString()).doesNotContain(B.name());
            }
        }
        assertThat(snapshot(B)).isEqualTo(before);
    }

    /** The provider's own staff reach no organization data through the organization-space endpoints. */
    @Test
    void providerStaffNeverReachOrganizationData() throws Exception {
        TenantContext superAdmin = new TenantContext("super", "", "", "", "SUPER_ADMIN", List.of(), false);
        String before = snapshot(B);
        for (String endpoint : TENANT_CASES.keySet()) {
            MvcResult result = mvc.perform(TENANT_CASES.get(endpoint).apply(new Target(B, B.site1(), B.agent1())).with(signedAs(superAdmin))).andReturn();
            assertNothingOf(B, "SUPER_ADMIN " + endpoint, result);
            assertNothingOf(A, "SUPER_ADMIN " + endpoint, result);
        }
        assertThat(snapshot(B)).isEqualTo(before);
    }

    @Test
    void serviceEndpointsRefuseMembers() throws Exception {
        for (String endpoint : SERVICE) {
            String[] parts = endpoint.split(" ", 2);
            String path = parts[1].replace("{organizationId}", B.id().toString()).replace("{organization}", B.id().toString())
                    .replace("{queueId}", "1");
            MvcResult result = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request(
                            org.springframework.http.HttpMethod.valueOf(parts[0]), path).param("subject", B.subject(B.admin())).param("site", B.site1().toString())
                    .contentType(MediaType.APPLICATION_JSON).content("{\"recipient\":\"x@y.test\",\"subject\":\"s\",\"body\":\"b\"}")
                    .with(signedAs(A.adminContext()))).andReturn();
            assertThat(result.getResponse().getStatus()).as(endpoint).isEqualTo(403);
            assertThat(result.getResponse().getContentAsString()).doesNotContain("ACTIVE");
        }
        // the services' own question: the REAL status of now, and whether the site takes new work
        String standing = mvc.perform(get("/internal/organizations/" + B.id() + "/standing").param("site", B.site1().toString())
                .with(signedAs(TenantContext.service("queue-service")))).andReturn().getResponse().getContentAsString();
        assertThat(standing).contains("\"status\":\"ACTIVE\"").contains("\"siteKnown\":true").contains("\"siteReadOnly\":false");
        // a site of another organization is not "known" for B
        String foreign = mvc.perform(get("/internal/organizations/" + B.id() + "/standing").param("site", A.site1().toString())
                .with(signedAs(TenantContext.service("queue-service")))).andReturn().getResponse().getContentAsString();
        assertThat(foreign).contains("\"siteKnown\":false");
    }

    @Test
    void forgedHeadersAreRefusedOnEveryNonPublicEndpoint() throws Exception {
        ContextSigner otherKey = new ContextSigner("another-key-not-shared-with-the-gateway-123", Clock.systemUTC(), Duration.ofSeconds(30));
        TenantContext claimed = B.adminContext();
        RequestPostProcessor unsigned = r -> {
            r.addHeader(ContextHeaders.SUBJECT, claimed.subject());
            r.addHeader(ContextHeaders.ORGANIZATION, claimed.organizationId());
            r.addHeader(ContextHeaders.ROLE, "ORG_ADMIN");
            r.addHeader(ContextHeaders.SITES, B.site1().toString());
            return r;
        };
        RequestPostProcessor wrongKey = r -> {
            otherKey.sign(claimed, r.getMethod(), r.getRequestURI()).forEach(r::addHeader);
            return r;
        };
        List<MockHttpServletRequestBuilder> requests = new ArrayList<>();
        TENANT_CASES.values().forEach(c -> requests.add(c.apply(new Target(B, B.site1(), B.agent1()))));
        requests.add(get("/internal/context").param("subject", B.subject(B.admin())));
        requests.add(get("/internal/organizations/" + B.id() + "/standing").param("site", B.site1().toString()));
        requests.add(post("/internal/organizations/" + B.id() + "/emails").contentType(MediaType.APPLICATION_JSON)
                .content("{\"recipient\":\"x@y.test\",\"subject\":\"s\",\"body\":\"b\"}"));
        PROVIDER_CASES.values().forEach(c -> requests.add(c.apply(B)));
        for (MockHttpServletRequestBuilder request : requests) {
            for (RequestPostProcessor forged : List.of(unsigned, wrongKey)) {
                MvcResult result = mvc.perform(request.with(forged)).andReturn();
                assertThat(result.getResponse().getStatus()).as(result.getRequest().getRequestURI() + " with forged headers").isEqualTo(401);
            }
        }
        // no caller at all: also refused
        for (Function<Target, MockHttpServletRequestBuilder> c : TENANT_CASES.values()) {
            assertThat(mvc.perform(c.apply(new Target(B, B.site1(), B.agent1()))).andReturn().getResponse().getStatus()).isEqualTo(401);
        }
    }

    // ---------------------------------------------------------------- helpers

    List<String> endpoints() {
        TreeSet<String> found = new TreeSet<>();
        for (RequestMappingInfo info : mappings.getHandlerMethods().keySet()) {
            for (String pattern : info.getPathPatternsCondition().getPatternValues()) {
                if (!pattern.startsWith("/error")) {
                    info.getMethodsCondition().getMethods().forEach(method -> found.add(method.name() + " " + pattern));
                }
            }
        }
        return new ArrayList<>(found);
    }

    RequestPostProcessor signedAs(TenantContext caller) {
        return request -> {
            signer.sign(caller, request.getMethod(), request.getRequestURI()).forEach(request::addHeader);
            return request;
        };
    }

    /** Refused, or an answer that holds nothing that belongs to the victim. */
    static void assertNothingOf(Org victim, String what, MvcResult result) throws Exception {
        int status = result.getResponse().getStatus();
        String body = result.getResponse().getContentAsString();
        assertThat(body).as(what + " leaks nothing of the victim").doesNotContain(victim.id().toString()).doesNotContain(victim.name())
                .doesNotContain(victim.site1().toString()).doesNotContain(victim.agent1().toString());
        if (status == 409 && CALLERS_OWN.stream().anyMatch(what::endsWith)) {
            return; // the caller's own billing answered by a business rule (e.g. NOTHING_TO_PAY): nothing of the victim involved
        }
        if (!(status == 200 || status == 201)) {
            assertThat(status).as(what + " answered " + status + " " + body).isIn(400, 403, 404);
        } else {
            // a success is only allowed on the caller's own organization (e.g. GET /me, a new site of A)
            List<String> allowed = new java.util.ArrayList<>(List.of("GET /api/platform/me", "GET /api/platform/sites", "GET /api/platform/staff", "POST /api/platform/sites",
                    "GET /api/platform/workspace", "PUT /api/platform/workspace",
                    "GET /api/platform/workspace/onboarding", "PUT /api/platform/workspace/onboarding", "GET /api/platform/workspace/arrival-code"));
            allowed.addAll(CALLERS_OWN);
            assertThat(allowed).as(what + " answered " + status).anyMatch(what::endsWith);
        }
    }

    /** Everything stored for one organization, as text (superuser: row security does not apply). */
    static String snapshot(Org org) throws Exception {
        StringBuilder all = new StringBuilder();
        try (Connection c = PostgresSupport.superuser()) {
            for (String sql : List.of("SELECT row_to_json(x)::text FROM organization x WHERE id = ? ORDER BY 1",
                    "SELECT row_to_json(x)::text FROM site x WHERE organization_id = ? ORDER BY 1",
                    "SELECT row_to_json(x)::text FROM membership x WHERE organization_id = ? ORDER BY 1",
                    "SELECT row_to_json(x)::text FROM membership_site x WHERE organization_id = ? ORDER BY 1",
                    "SELECT row_to_json(x)::text FROM signup_session x WHERE organization_id = ? ORDER BY 1",
                    "SELECT row_to_json(x)::text FROM audit_log x WHERE organization_id = ? ORDER BY 1")) {
                try (PreparedStatement s = c.prepareStatement(sql)) {
                    s.setObject(1, org.id());
                    try (ResultSet rs = s.executeQuery()) {
                        while (rs.next()) {
                            all.append(rs.getString(1)).append('\n');
                        }
                    }
                }
            }
        }
        assertThat(all).as(org.name() + " has data to protect").contains("site").contains("ORG_ADMIN");
        return all.toString();
    }

    static void resetData() throws Exception {
        try (Connection c = PostgresSupport.superuser(); Statement s = c.createStatement()) {
            for (Org old : new Org[]{A, B}) {
                if (old == null) {
                    continue;
                }
                for (String table : List.of("support_grant", "payment_invoice", "payment", "invoice", "subscription", "status_history", "notification_log", "audit_log", "email_outbox", "signup_session", "email_verification", "membership_site", "membership", "site")) {
                    s.execute("DELETE FROM " + table + " WHERE organization_id = '" + old.id() + "'");
                }
                s.execute("DELETE FROM organization WHERE id = '" + old.id() + "'");
            }
            A = A == null ? Org.create("a-" + UUID.randomUUID()) : A;
            B = B == null ? Org.create("b-" + UUID.randomUUID()) : B;
            for (Org o : List.of(A, B)) {
                s.execute(("INSERT INTO organization (id, name, type, plan_code, status, due_date, created_at)"
                        + " VALUES ('%s', '%s', 'clinic', 'MULTI_SITES', 'ACTIVE', DATE '2026-12-01', TIMESTAMPTZ '2026-11-01 09:00:00+00')").formatted(o.id(), o.name()));
                for (UUID site : List.of(o.site1(), o.site2())) {
                    s.execute(("INSERT INTO site (id, organization_id, name, city, address, short_name, color, tint, opens_at, closes_at, created_at)"
                            + " VALUES ('%s', '%s', 'site %s', 'Rabat', 'A', 'S', '#1fa38a', '#e0f4ec', '09:00', '17:00', TIMESTAMPTZ '2026-11-01 09:00:00+00')")
                            .formatted(site, o.id(), site));
                }
                Object[][] members = {{o.admin(), "ORG_ADMIN", List.of(o.site1(), o.site2())}, {o.manager1(), "MANAGER", List.of(o.site1())},
                        {o.agent1(), "AGENT", List.of(o.site1())}, {o.agent2(), "AGENT", List.of(o.site2())}};
                for (Object[] m : members) {
                    s.execute(("INSERT INTO membership (id, organization_id, user_subject, email, display_name, role, email_verified, created_at)"
                            + " VALUES ('%s', '%s', '%s', '%s@%s.test', 'member %s', '%s', true, TIMESTAMPTZ '2026-11-01 09:00:00+00')")
                            .formatted(m[0], o.id(), o.subject((UUID) m[0]), m[0], o.name(), m[0], m[1]));
                    @SuppressWarnings("unchecked")
                    List<UUID> sites = (List<UUID>) m[2];
                    for (UUID site : sites) {
                        s.execute("INSERT INTO membership_site (membership_id, site_id, organization_id) VALUES ('%s', '%s', '%s')".formatted(m[0], site, o.id()));
                    }
                }
                s.execute("INSERT INTO subscription (organization_id, provider, created_at) VALUES ('%s', 'FAKE', TIMESTAMPTZ '2026-11-01 09:00:00+00')".formatted(o.id()));
                s.execute(("INSERT INTO invoice (id, organization_id, number, kind, plan_code, period_start, period_end, due_date, status, issued_at, paid_at)"
                        + " VALUES ('%s', '%s', '%s', 'FIRST_MONTH', 'MULTI_SITES', DATE '2026-11-01', DATE '2026-11-30', DATE '2026-11-01', 'PAID',"
                        + " TIMESTAMPTZ '2026-11-01 09:00:00+00', TIMESTAMPTZ '2026-11-01 09:00:00+00')").formatted(UUID.randomUUID(), o.id(), "T-" + UUID.randomUUID().toString().substring(0, 12)));
                s.execute(("INSERT INTO signup_session (id, organization_id, token_hash, expires_at)"
                        + " VALUES ('%s', '%s', '%s', TIMESTAMPTZ '2026-12-31 00:00:00+00')").formatted(o.signup(), o.id(), Tokens.hash(o.token())));
            }
        }
    }
}
