package ma.ensa.queueservice.isolation;

import ma.ensa.tiko.context.ContextHeaders;
import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextFilter;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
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
 * Every endpoint of the service, discovered from Spring itself, is attacked:
 * <ul>
 *     <li>an ORG_ADMIN of organization A against the data of organization B;</li>
 *     <li>a MANAGER and an AGENT of site A1 against site A2 of their own organization;</li>
 *     <li>requests with forged X-Auth-* headers (no signature, or another key).</li>
 * </ul>
 * Each attack must be refused (403/404) or see nothing (an empty list), and the victim's rows must
 * be exactly the same afterwards. The same calls on the caller's own data must work, so a refusal
 * proves isolation and not a broken endpoint. A new endpoint without a case here fails the build.
 */
@SpringBootTest
class EndpointIsolationTest {

    static final String URL = QueueTestDatabase.create("queue_isolation");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> URL);
        registry.add("spring.datasource.username", () -> QueueTestDatabase.APP_USER);
        registry.add("spring.datasource.password", () -> QueueTestDatabase.APP_PASSWORD);
        registry.add("tiko.context.key", () -> QueueTestDatabase.KEY);
    }

    /** The data of one site: a queue with a CALLED and a WAITING ticket, and opening hours. */
    record Target(String org, String site, long queue, UUID calledTicket, UUID waitingTicket) {
    }

    static final Target A1 = new Target("org-a", "site-a1", 101, uuid(1), uuid(2));
    static final Target A2 = new Target("org-a", "site-a2", 102, uuid(3), uuid(4));
    static final Target B1 = new Target("org-b", "site-b1", 103, uuid(5), uuid(6));

    static final TenantContext ADMIN_A = new TenantContext("admin-a", "admin@a.test", "org-a", "ACTIVE", "ORG_ADMIN", List.of("site-a1", "site-a2"), false, List.of("MANAGER_ROLE", "TICKET_TRANSFER", "BRANDING", "EXPORT", "REMINDERS", "FULL_STATS", "AUDIT"));
    static final TenantContext MANAGER_A1 = new TenantContext("manager-a1", "manager@a.test", "org-a", "ACTIVE", "MANAGER", List.of("site-a1"), false, List.of("MANAGER_ROLE", "TICKET_TRANSFER", "BRANDING", "EXPORT", "REMINDERS", "FULL_STATS", "AUDIT"));
    static final TenantContext AGENT_A1 = new TenantContext("agent-a1", "agent@a.test", "org-a", "ACTIVE", "AGENT", List.of("site-a1"), false, List.of("MANAGER_ROLE", "TICKET_TRANSFER", "BRANDING", "EXPORT", "REMINDERS", "FULL_STATS", "AUDIT"));

    static final String QUEUE_BODY = "{\"name\":\"Renamed\",\"prefix\":\"Z\",\"avgServiceMinutes\":3,\"counter\":\"P9\"}";

    /** One request per endpoint, aimed at a target site. Add one when you add an endpoint. */
    static final Map<String, Function<Target, MockHttpServletRequestBuilder>> CASES = Map.ofEntries(
            entry("GET /api/queues", t -> get("/api/queues").param("siteId", t.site())),
            entry("POST /api/queues", t -> post("/api/queues").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"siteId\":\"" + t.site() + "\",\"name\":\"New\",\"prefix\":\"N\",\"avgServiceMinutes\":3,\"counter\":\"P1\"}")),
            entry("PUT /api/queues/{id}", t -> put("/api/queues/" + t.queue()).contentType(MediaType.APPLICATION_JSON).content(QUEUE_BODY)),
            entry("DELETE /api/queues/{id}", t -> delete("/api/queues/" + t.queue())),
            entry("GET /api/queues/{id}/counter", t -> get("/api/queues/" + t.queue() + "/counter")),
            entry("GET /api/queues/{id}/check-in-code", t -> get("/api/queues/" + t.queue() + "/check-in-code")),
            entry("POST /api/queues/{id}/call-next", t -> post("/api/queues/" + t.queue() + "/call-next")),
            entry("PUT /api/queues/{id}/status", t -> put("/api/queues/" + t.queue() + "/status").contentType(MediaType.APPLICATION_JSON).content("{\"open\":false}")),
            entry("POST /api/tickets/{id}/start", t -> post("/api/tickets/" + t.calledTicket() + "/start")),
            entry("POST /api/tickets/{id}/served", t -> post("/api/tickets/" + t.calledTicket() + "/served")),
            entry("POST /api/tickets/{id}/no-show", t -> post("/api/tickets/" + t.calledTicket() + "/no-show")),
            entry("GET /api/site-hours/{siteId}", t -> get("/api/site-hours/" + t.site())),
            entry("POST /api/tickets/{id}/transfer", t -> post("/api/tickets/" + t.waitingTicket() + "/transfer").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"toQueueId\":" + t.queue() + "}")),
            entry("GET /api/tickets/export", t -> get("/api/tickets/export").param("siteId", t.site()).param("from", "2026-11-01").param("to", "2026-11-30")),
            entry("GET /api/export/full", t -> get("/api/export/full")),
            entry("GET /api/stats", t -> get("/api/stats").param("siteId", t.site())),
            entry("GET /api/stats/full", t -> get("/api/stats/full").param("siteId", t.site()).param("from", "2026-11-01").param("to", "2026-11-30")),
            entry("PUT /api/site-hours/{siteId}", t -> put("/api/site-hours/" + t.site()).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"intervals\":[{\"dayOfWeek\":2,\"opensAt\":\"09:00\",\"closesAt\":\"10:00\"}]}")),
            // supervision: who is at which counter, which counters are busy (lists of the caller's scope only)
            entry("GET /api/queues/counter-presence", t -> get("/api/queues/counter-presence")),
            entry("GET /api/queues/occupied-counters", t -> get("/api/queues/occupied-counters")),
            // a walk-in registered at the desk, by the queue's public code
            entry("POST /api/queues/assisted-arrivals", t -> post("/api/queues/assisted-arrivals").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"queueCode\":\"code-" + t.site() + "\",\"name\":\"Visiteur\",\"requestId\":\"" + UUID.randomUUID() + "\"}")));

    /**
     * The citizen's own tickets: reached with a CITIZEN context only (the gateway checks the
     * enrolment); staff and forged callers are refused below. Ownership is covered by
     * AppointmentArrivalOwnerTest and scripts/e2e/scenario.py (sections 4 and 6).
     */
    static final Map<String, java.util.function.Supplier<MockHttpServletRequestBuilder>> CITIZEN = Map.of(
            "GET /api/citizen/tickets", () -> get("/api/citizen/tickets"),
            "POST /api/citizen/tickets/{code}", () -> post("/api/citizen/tickets/code-site-b1").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"name\":\"x\",\"proof\":\"forged\",\"requestId\":\"" + UUID.randomUUID() + "\"}"));

    /**
     * The agent's own desk: needs the agent's stations from organization-service, so it is
     * exercised end to end by scripts/e2e/scenario.py (section 5). Here: only an AGENT, signed.
     */
    static final Map<String, java.util.function.Supplier<MockHttpServletRequestBuilder>> AGENT_ONLY = Map.of(
            "POST /api/queues/agent-desk", () -> post("/api/queues/agent-desk").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"counterId\":\"" + UUID.randomUUID() + "\",\"paused\":false,\"release\":false}"));

    @Autowired
    WebApplicationContext context;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping mappings;

    /** The real filter, as the service registers it (plain MockMvc would skip servlet filters). */
    @Autowired
    FilterRegistrationBean<TenantContextFilter> tenantContextFilter;

    MockMvc mvc;
    final ContextSigner signer = new ContextSigner(QueueTestDatabase.KEY, Clock.systemUTC(), Duration.ofSeconds(30));

    @BeforeEach
    void setUp() throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(tenantContextFilter.getFilter()).build();
        resetData();
    }

    // ---------------------------------------------------------------- the tests

    /**
     * Customers (no account): the QR code's queue code and the ticket id are the only keys; no
     * organization or site id is ever sent. Covered by PublicQueueTest (real status, read-only).
     */
    static final java.util.Set<String> PUBLIC = java.util.Set.of("GET /api/public/queues/{code}", "GET /api/public/organizations/{slug}/queues", "POST /api/public/queues/{code}/tickets",
            "GET /api/public/tickets/{id}", "POST /api/public/tickets/{id}/cancel",
            "POST /api/public/tickets/{id}/departure");
    /** platform-service only (signed SERVICE caller), see PublicQueueTest. */
    static final java.util.Set<String> SERVICE = java.util.Set.of("POST /internal/organizations/{organizationId}/purge", "GET /internal/booking-queue", "GET /internal/queue-reference", "POST /internal/appointment-arrivals",
            "POST /internal/tickets/queues/{code}", "GET /internal/tickets/{id}", "POST /internal/tickets/{id}/cancel",
            "POST /internal/tickets/{id}/departure",
            // appointment-service (staff booking), notification-service (ticket stream), organization-service (provisioning)
            "GET /internal/staff-booking-queue", "GET /internal/ticket-stream/{id}", "POST /internal/service-queues");

    @Test
    void everyEndpointHasAnAttackCase() {
        java.util.Set<String> classified = new java.util.TreeSet<>(CASES.keySet());
        classified.addAll(PUBLIC);
        classified.addAll(SERVICE);
        classified.addAll(CITIZEN.keySet());
        classified.addAll(AGENT_ONLY.keySet());
        assertThat(endpoints()).as("endpoints of the service vs attack cases in this test")
                .containsExactlyInAnyOrderElementsOf(classified);
    }

    /** The provider's staff (SUPER_ADMIN, SUPPORT) have no organization: no customer data, no write. */
    @Test
    void providerStaffNeverSeeCustomerData() throws Exception {
        String before = snapshot(B1.site());
        for (String role : List.of("SUPER_ADMIN", "SUPPORT")) {
            TenantContext provider = new TenantContext("provider", "boss@provider.test", "", "", role, List.of(), false);
            for (String endpoint : CASES.keySet()) {
                resetData();
                MvcResult result = mvc.perform(CASES.get(endpoint).apply(B1).with(signedAs(provider))).andReturn();
                assertThat(result.getResponse().getStatus()).as(role + " " + endpoint).isIn(403, 404);
                assertThat(result.getResponse().getContentAsString()).doesNotContain("called-").doesNotContain("waiting-").doesNotContain("queue-");
                assertThat(snapshot(B1.site())).isEqualTo(before);
            }
        }
    }

    @Test
    void anOrganizationNeverReachesTheDataOfAnother() throws Exception {
        String before = snapshot(B1.site());
        for (String endpoint : CASES.keySet()) {
            resetData();
            MvcResult result = mvc.perform(CASES.get(endpoint).apply(B1).with(signedAs(ADMIN_A))).andReturn();
            assertRefusedOrEmpty(endpoint, result, B1);
            assertThat(snapshot(B1.site())).as(endpoint + " left organization B untouched").isEqualTo(before);
        }
    }

    @Test
    void staffOfOneSiteNeverReachesAnotherSite() throws Exception {
        String before = snapshot(A2.site());
        for (TenantContext caller : List.of(MANAGER_A1, AGENT_A1)) {
            for (String endpoint : CASES.keySet()) {
                resetData();
                MvcResult result = mvc.perform(CASES.get(endpoint).apply(A2).with(signedAs(caller))).andReturn();
                assertRefusedOrEmpty(caller.role() + " " + endpoint, result, A2);
                assertThat(snapshot(A2.site())).as(caller.role() + " " + endpoint + " left site A2 untouched").isEqualTo(before);
            }
        }
    }

    @Test
    void theSameCallsWorkOnTheCallersOwnData() throws Exception {
        for (TenantContext caller : List.of(ADMIN_A, MANAGER_A1)) {
            for (String endpoint : CASES.keySet()) {
                resetData();
                if (endpoint.equals("POST /api/tickets/{id}/served")) {
                    mvc.perform(post("/api/tickets/" + A1.calledTicket() + "/start").with(signedAs(AGENT_A1)));
                }
                MvcResult result = mvc.perform(CASES.get(endpoint).apply(A1).with(signedAs(caller))).andReturn();
                int status = result.getResponse().getStatus();
                if (endpoint.equals("POST /api/tickets/{id}/start") || endpoint.equals("POST /api/tickets/{id}/served")
                        || endpoint.equals("POST /api/tickets/{id}/no-show")) {
                    // only the agent who called the ticket acts on it
                    assertThat(status).as(endpoint).isEqualTo(403);
                } else if (endpoint.equals("POST /api/tickets/{id}/transfer")) {
                    // reached the ticket, refused by the rule: it is already in that queue
                    assertThat(result.getResponse().getContentAsString()).as(endpoint).contains("INVALID");
                } else if (endpoint.equals("GET /api/export/full") && caller == MANAGER_A1) {
                    // the full export is the ORG_ADMIN's
                    assertThat(status).as(endpoint).isEqualTo(403);
                } else if (endpoint.equals("POST /api/queues/{id}/call-next")) {
                    assertThat(result.getResponse().getContentAsString()).as(endpoint).contains("COUNTER_OCCUPIED");
                } else if (endpoint.equals("DELETE /api/queues/{id}")) {
                    // reached the queue and refused by the business rule: it has tickets
                    assertThat(result.getResponse().getContentAsString()).as(endpoint).contains("QUEUE_HAS_TICKETS");
                } else {
                    assertThat(status).as(caller.role() + " " + endpoint + " on its own site").isIn(200, 201, 204);
                }
            }
        }
        resetData();
        assertThat(mvc.perform(get("/api/queues").param("siteId", A1.site()).with(signedAs(AGENT_A1))).andReturn()
                .getResponse().getContentAsString()).contains("queue-site-a1");
    }

    @Test
    void staffCannotUseTheCitizenOrAnotherAgentsEndpoints() throws Exception {
        String before = snapshot(B1.site());
        for (TenantContext staff : List.of(ADMIN_A, MANAGER_A1, AGENT_A1)) {
            for (var endpoint : CITIZEN.entrySet()) {
                resetData();
                int status = mvc.perform(endpoint.getValue().get().with(signedAs(staff))).andReturn().getResponse().getStatus();
                assertThat(status).as(staff.role() + " " + endpoint.getKey()).isIn(403, 404);
            }
        }
        for (TenantContext notAnAgent : List.of(ADMIN_A, MANAGER_A1)) {
            for (var endpoint : AGENT_ONLY.entrySet()) {
                int status = mvc.perform(endpoint.getValue().get().with(signedAs(notAnAgent))).andReturn().getResponse().getStatus();
                assertThat(status).as(notAnAgent.role() + " " + endpoint.getKey()).isEqualTo(403);
            }
        }
        TenantContext claimed = new TenantContext("attacker", "x@b.test", "org-b", "ACTIVE", "CITIZEN", List.of(), false);
        ContextSigner otherKey = new ContextSigner("another-key-not-shared-with-the-gateway-123", Clock.systemUTC(), Duration.ofSeconds(30));
        for (var endpoint : java.util.stream.Stream.concat(CITIZEN.entrySet().stream(), AGENT_ONLY.entrySet().stream()).toList()) {
            int status = mvc.perform(endpoint.getValue().get().with(r -> {
                otherKey.sign(claimed, r.getMethod(), r.getRequestURI()).forEach(r::addHeader);
                return r;
            })).andReturn().getResponse().getStatus();
            assertThat(status).as(endpoint.getKey() + " with forged headers").isEqualTo(401);
        }
        assertThat(snapshot(B1.site())).isEqualTo(before);
    }

    @Test
    void forgedHeadersAreRefusedOnEveryEndpoint() throws Exception {
        ContextSigner otherKey = new ContextSigner("another-key-not-shared-with-the-gateway-123", Clock.systemUTC(), Duration.ofSeconds(30));
        TenantContext claimed = new TenantContext("attacker", "x@b.test", "org-b", "ACTIVE", "ORG_ADMIN", List.of("site-b1"), false);
        for (String endpoint : CASES.keySet()) {
            RequestPostProcessor unsigned = r -> {
                r.addHeader(ContextHeaders.SUBJECT, "attacker");
                r.addHeader(ContextHeaders.ORGANIZATION, "org-b");
                r.addHeader(ContextHeaders.ROLE, "ORG_ADMIN");
                r.addHeader(ContextHeaders.SITES, "site-b1");
                return r;
            };
            RequestPostProcessor wrongKey = r -> {
                otherKey.sign(claimed, r.getMethod(), r.getRequestURI()).forEach(r::addHeader);
                return r;
            };
            for (RequestPostProcessor forged : List.of(unsigned, wrongKey)) {
                resetData();
                MvcResult result = mvc.perform(CASES.get(endpoint).apply(B1).with(forged)).andReturn();
                assertThat(result.getResponse().getStatus()).as(endpoint + " with forged headers").isEqualTo(401);
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    List<String> endpoints() {
        TreeSet<String> found = new TreeSet<>();
        for (RequestMappingInfo info : mappings.getHandlerMethods().keySet()) {
            for (String pattern : info.getPathPatternsCondition().getPatternValues()) {
                if (pattern.startsWith("/error")) {
                    continue;
                }
                info.getMethodsCondition().getMethods().forEach(method -> found.add(method.name() + " " + pattern));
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

    static void assertRefusedOrEmpty(String what, MvcResult result, Target victim) throws Exception {
        int status = result.getResponse().getStatus();
        String body = result.getResponse().getContentAsString();
        boolean refused = status == 403 || status == 404;
        // a read may answer 200 when nothing of the victim is in it (an empty list, a CSV header,
        // zero statistics, the caller's own export)
        boolean sawNothing = "GET".equals(result.getRequest().getMethod()) && status == 200
                && !(body.contains("queue-" + victim.site()) || body.contains("called-" + victim.site())
                        || body.contains("waiting-" + victim.site()) || body.contains(victim.calledTicket().toString()));
        assertThat(refused || sawNothing).as(what + " answered " + status + " " + body).isTrue();
    }

    static UUID uuid(int n) {
        return UUID.fromString("00000000-0000-4000-8000-%012d".formatted(n));
    }

    /** Everything stored for one site, as text (read as superuser: row security does not apply). */
    static String snapshot(String site) throws Exception {
        StringBuilder all = new StringBuilder();
        try (Connection c = QueueTestDatabase.superuser(URL)) {
            for (String table : List.of("establishment", "service_queue", "ticket", "weekly_hours")) {
                try (PreparedStatement s = c.prepareStatement("SELECT row_to_json(x)::text FROM " + table + " x WHERE site_id = ? ORDER BY 1")) {
                    s.setString(1, site);
                    try (ResultSet rs = s.executeQuery()) {
                        while (rs.next()) {
                            all.append(table).append(' ').append(rs.getString(1)).append('\n');
                        }
                    }
                }
            }
        }
        assertThat(all).as("site " + site + " has data to protect").contains("ticket");
        return all.toString();
    }

    static void resetData() throws Exception {
        try (Connection c = QueueTestDatabase.superuser(URL); Statement s = c.createStatement()) {
            s.execute("TRUNCATE ticket, weekly_hours, service_queue, establishment CASCADE");
            for (Target t : List.of(A1, A2, B1)) {
                s.execute("INSERT INTO establishment (id, organization_id, site_id, active) VALUES ('%s', '%s', '%s', true)".formatted(t.site(), t.org(), t.site()));
                s.execute(("INSERT INTO service_queue (id, establishment_id, organization_id, site_id, name, prefix, avg_service_minutes, counter, last_number, is_open, public_code)"
                        + " VALUES (%d, '%s', '%s', '%s', 'queue-%s', 'A', 5, 'P1', 2, true, 'code-%s')").formatted(t.queue(), t.site(), t.org(), t.site(), t.site(), t.site()));
                s.execute(("INSERT INTO ticket (id, queue_id, organization_id, site_id, number, code, status, owner_name, created_at, called_at)"
                        + " VALUES ('%s', %d, '%s', '%s', 1, 'A-001', 'CALLED', 'called-%s', TIMESTAMPTZ '2026-11-21 09:00:00+00', TIMESTAMPTZ '2026-11-21 09:05:00+00')").formatted(t.calledTicket(), t.queue(), t.org(), t.site(), t.site()));
                s.execute(("INSERT INTO ticket (id, queue_id, organization_id, site_id, number, code, status, owner_name, created_at)"
                        + " VALUES ('%s', %d, '%s', '%s', 2, 'A-002', 'WAITING', 'waiting-%s', TIMESTAMPTZ '2026-11-21 09:01:00+00')").formatted(t.waitingTicket(), t.queue(), t.org(), t.site(), t.site()));
                // fixed ids: the snapshot must only change if an attack changed something
                s.execute(("INSERT INTO weekly_hours (id, establishment_id, organization_id, site_id, day_of_week, opens_at, closes_at)"
                        + " VALUES (%d, '%s', '%s', '%s', 1, '08:00', '12:00')").formatted(t.queue(), t.site(), t.org(), t.site()));
            }
        }
    }
}
