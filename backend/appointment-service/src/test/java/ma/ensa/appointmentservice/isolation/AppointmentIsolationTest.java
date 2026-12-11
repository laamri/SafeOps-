package ma.ensa.appointmentservice.isolation;

import ma.ensa.tiko.context.ContextHeaders;
import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextFilter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Every endpoint, discovered from Spring, attacked across organizations and across sites, and
 * with forged headers. Attacks must be refused or see nothing, and leave the victim's rows
 * unchanged; the same calls on the caller's own data must work. A new endpoint without a case
 * here fails the build. The tables are guarded by forced row-level security; a fresh start is empty.
 */
@SpringBootTest
class AppointmentIsolationTest {

    static final String URL = AppointmentTestDatabase.create("appointments_isolation");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> URL);
        registry.add("spring.datasource.username", () -> AppointmentTestDatabase.APP_USER);
        registry.add("spring.datasource.password", () -> AppointmentTestDatabase.APP_PASSWORD);
        registry.add("tiko.context.key", () -> AppointmentTestDatabase.KEY);
    }

    record Target(String org, String site, UUID booked) {
    }

    static final Target A1 = new Target("org-a", "site-a1", uuid(1));
    static final Target A2 = new Target("org-a", "site-a2", uuid(2));
    static final Target B1 = new Target("org-b", "site-b1", uuid(3));

    static final TenantContext ADMIN_A = new TenantContext("admin-a", "", "org-a", "ACTIVE", "ORG_ADMIN", List.of("site-a1", "site-a2"), false, List.of("MANAGER_ROLE", "TICKET_TRANSFER", "BRANDING", "EXPORT", "REMINDERS", "FULL_STATS", "AUDIT"));
    static final TenantContext MANAGER_A1 = new TenantContext("manager-a1", "", "org-a", "ACTIVE", "MANAGER", List.of("site-a1"), false, List.of("MANAGER_ROLE", "TICKET_TRANSFER", "BRANDING", "EXPORT", "REMINDERS", "FULL_STATS", "AUDIT"));
    static final TenantContext AGENT_A1 = new TenantContext("agent-a1", "", "org-a", "ACTIVE", "AGENT", List.of("site-a1"), false, List.of("MANAGER_ROLE", "TICKET_TRANSFER", "BRANDING", "EXPORT", "REMINDERS", "FULL_STATS", "AUDIT"));

    static final Map<String, Function<Target, MockHttpServletRequestBuilder>> CASES = Map.ofEntries(
            entry("GET /api/appointments", t -> get("/api/appointments").param("siteId", t.site())),
            entry("GET /api/appointments/export", t -> get("/api/appointments/export").param("siteId", t.site())),
            entry("GET /api/appointments/export/full", t -> get("/api/appointments/export/full")),
            entry("POST /api/appointments", t -> post("/api/appointments").contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .content("{\"siteId\":\"" + t.site() + "\",\"queueId\":1,\"startsAt\":\"2030-01-07T09:00:00Z\",\"reason\":\"Visite\",\"customerName\":\"Nadia\"}")),
            entry("POST /api/appointments/{id}/complete", t -> post("/api/appointments/" + t.booked() + "/complete")),
            entry("POST /api/appointments/{id}/cancel", t -> post("/api/appointments/" + t.booked() + "/cancel")),
            entry("POST /api/appointments/{id}/no-show", t -> post("/api/appointments/" + t.booked() + "/no-show")),
            // the desk checks a citizen in for their appointment: inside the appointment's organization only
            entry("POST /api/appointments/{id}/assisted-arrival", t -> post("/api/appointments/" + t.booked() + "/assisted-arrival")));

    /** queue-service, as seen by appointment-service: the queue of the target site, open every day. */
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    ma.ensa.appointmentservice.domain.BookingQueueClient queues;

    @Autowired
    WebApplicationContext context;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping mappings;

    /** The real filter, as the service registers it (plain MockMvc would skip servlet filters). */
    @Autowired
    FilterRegistrationBean<TenantContextFilter> tenantContextFilter;

    MockMvc mvc;
    final ContextSigner signer = new ContextSigner(AppointmentTestDatabase.KEY, Clock.systemUTC(), Duration.ofSeconds(30));

    @BeforeEach
    void setUp() throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(tenantContextFilter.getFilter()).build();
        org.mockito.Mockito.when(queues.getForStaff(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString())).thenAnswer(call -> new ma.ensa.appointmentservice.domain.BookingQueueClient.BookingQueue(
                call.getArgument(0), call.getArgument(1), call.getArgument(2), "Visite",
                java.util.stream.IntStream.rangeClosed(1, 7).mapToObj(day -> new ma.ensa.appointmentservice.domain.BookingQueueClient.Hours(
                        day, java.time.LocalTime.of(0, 0), java.time.LocalTime.of(23, 30))).toList(), 30, null, List.of()));
        resetData();
    }

    @Test
    void everyEndpointHasAnAttackCase() {
        java.util.Set<String> classified = new java.util.TreeSet<>(CASES.keySet());
        // platform-service only (signed SERVICE caller), see AppointmentStandingTest
        classified.add("POST /internal/organizations/{organizationId}/purge");
        // anonymous: the slots of a queue and the appointment behind its secret token (booking needs an account)
        classified.addAll(List.of("GET /api/public/appointments/queues/{code}/slots", "GET /api/public/appointments/{token}",
                "POST /api/public/appointments/{token}/cancel", "POST /api/public/appointments/{token}/check-in"));
        classified.addAll(List.of("GET /api/citizen/appointments",
                "POST /api/citizen/appointments/queues/{code}", "POST /api/citizen/appointments/{id}/cancel",
                "POST /api/citizen/appointments/{id}/check-in", "GET /api/citizen/appointments/{id}/slots",
                "POST /api/citizen/appointments/{id}/reschedule"));
        assertThat(endpoints()).containsExactlyInAnyOrderElementsOf(classified);
    }

    @Test
    void aStaffAppointmentIdDoesNotGrantPublicAccess() throws Exception {
        for (Target target : List.of(A1, A2, B1)) {
            String path = "/api/public/appointments/" + target.booked();
            assertThat(mvc.perform(get(path)).andReturn().getResponse().getStatus()).isEqualTo(404);
            assertThat(mvc.perform(post(path + "/cancel")).andReturn().getResponse().getStatus()).isEqualTo(404);
            assertThat(mvc.perform(post(path + "/check-in").contentType("application/json")
                    .content("{\"proof\":\"untrusted\"}")).andReturn().getResponse().getStatus()).isEqualTo(404);
        }
    }

    @Test
    void aCitizenCannotManageAnAppointmentUsingItsInternalIdAlone() throws Exception {
        try (Connection c = AppointmentTestDatabase.superuser(URL);
             var owner = c.prepareStatement("UPDATE appointment SET owner_subject = ? WHERE id = ?")) {
            owner.setString(1, "appointment-owner");
            owner.setObject(2, A1.booked());
            owner.executeUpdate();
        }
        TenantContext citizen = new TenantContext("other-citizen", "", "", "", TenantContext.CITIZEN, List.of(), false);
        TenantContext owner = new TenantContext("appointment-owner", "", "", "", TenantContext.CITIZEN, List.of(), false);
        String path = "/api/citizen/appointments";
        var ownBookings = mvc.perform(get(path).with(signedAs(owner))).andReturn().getResponse();
        assertThat(ownBookings.getStatus()).isEqualTo(200);
        assertThat(ownBookings.getContentAsString()).contains(A1.booked().toString()).doesNotContain(B1.booked().toString());
        assertThat(mvc.perform(get(path)).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mvc.perform(get(path).with(signedAs(citizen))).andReturn().getResponse().getContentAsString())
                .isEqualTo("[]");
        assertThat(mvc.perform(post(path + "/" + A1.booked() + "/cancel").with(signedAs(citizen)))
                .andReturn().getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void anOrganizationNeverReachesTheDataOfAnother() throws Exception {
        String before = snapshot(B1.site());
        for (String endpoint : CASES.keySet()) {
            resetData();
            assertRefusedOrEmpty(endpoint, mvc.perform(CASES.get(endpoint).apply(B1).with(signedAs(ADMIN_A))).andReturn(), B1);
            assertThat(snapshot(B1.site())).as(endpoint).isEqualTo(before);
        }
    }

    @Test
    void staffOfOneSiteNeverReachesAnotherSite() throws Exception {
        String before = snapshot(A2.site());
        for (TenantContext caller : List.of(MANAGER_A1, AGENT_A1)) {
            for (String endpoint : CASES.keySet()) {
                resetData();
                assertRefusedOrEmpty(caller.role() + " " + endpoint, mvc.perform(CASES.get(endpoint).apply(A2).with(signedAs(caller))).andReturn(), A2);
                assertThat(snapshot(A2.site())).as(caller.role() + " " + endpoint).isEqualTo(before);
            }
        }
    }

    @Test
    void theSameCallsWorkOnTheCallersOwnData() throws Exception {
        for (TenantContext caller : List.of(ADMIN_A, MANAGER_A1, AGENT_A1)) {
            for (String endpoint : CASES.keySet()) {
                resetData();
                MvcResult result = mvc.perform(CASES.get(endpoint).apply(A1).with(signedAs(caller))).andReturn();
                if (endpoint.startsWith("GET /api/appointments/export")) {
                    // the regular export is for MANAGER and ORG_ADMIN, the full export for the ORG_ADMIN
                    boolean allowed = endpoint.endsWith("/full") ? caller == ADMIN_A : caller != AGENT_A1;
                    assertThat(result.getResponse().getStatus()).as(caller.role() + " " + endpoint).isEqualTo(allowed ? 200 : 403);
                    continue;
                }
                if (endpoint.equals("POST /api/appointments/{id}/assisted-arrival")) {
                    // ORG_ADMIN and MANAGER reach the appointment; it is not within its check-in window
                    if (caller == AGENT_A1) assertThat(result.getResponse().getStatus()).as(endpoint).isEqualTo(403);
                    else assertThat(result.getResponse().getContentAsString()).as(caller.role() + " " + endpoint).contains("CHECK_IN_WINDOW");
                    continue;
                }
                if (endpoint.equals("POST /api/appointments")) {
                    assertThat(result.getResponse().getStatus()).as(caller.role() + " " + endpoint).isEqualTo(201);
                    continue;
                }
                assertThat(result.getResponse().getStatus()).as(caller.role() + " " + endpoint).isEqualTo(200);
                assertThat(result.getResponse().getContentAsString()).contains(A1.booked().toString());
            }
        }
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
                assertThat(result.getResponse().getContentAsString()).doesNotContain(B1.booked().toString());
            }
        }
        assertThat(snapshot(B1.site())).isEqualTo(before);
    }

    @Test
    void forgedHeadersAreRefusedOnEveryEndpoint() throws Exception {
        ContextSigner otherKey = new ContextSigner("another-key-not-shared-with-the-gateway-123", Clock.systemUTC(), Duration.ofSeconds(30));
        TenantContext claimed = new TenantContext("attacker", "", "org-b", "ACTIVE", "ORG_ADMIN", List.of("site-b1"), false);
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
                assertThat(mvc.perform(CASES.get(endpoint).apply(B1).with(forged)).andReturn().getResponse().getStatus())
                        .as(endpoint).isEqualTo(401);
            }
        }
        assertThat(snapshot(B1.site())).contains("BOOKED");
    }

    @Test
    void theTableIsGuardedByForcedRowLevelSecurity() throws Exception {
        try (Connection c = AppointmentTestDatabase.superuser(URL); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("""
                     SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                     WHERE n.nspname = 'public' AND c.relkind = 'r'
                       AND EXISTS (SELECT 1 FROM information_schema.columns col
                                   WHERE col.table_schema = 'public' AND col.table_name = c.relname AND col.column_name = 'organization_id')
                       AND NOT (c.relrowsecurity AND c.relforcerowsecurity
                                AND EXISTS (SELECT 1 FROM pg_policy p WHERE p.polrelid = c.oid))""")) {
            List<String> unguarded = new ArrayList<>();
            while (rs.next()) {
                unguarded.add(rs.getString(1));
            }
            assertThat(unguarded).isEmpty();
        }
    }

    @Test
    void aFreshStartHoldsNoAppointment() throws Exception {
        String fresh = AppointmentTestDatabase.create("appointments_fresh");
        org.flywaydb.core.Flyway.configure().dataSource(fresh, AppointmentTestDatabase.APP_USER, AppointmentTestDatabase.APP_PASSWORD).load().migrate();
        try (Connection c = AppointmentTestDatabase.superuser(fresh); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT count(*) FROM appointment")) {
            rs.next();
            assertThat(rs.getLong(1)).isZero();
        }
    }

    // ---------------------------------------------------------------- helpers

    List<String> endpoints() {
        TreeSet<String> found = new TreeSet<>();
        for (RequestMappingInfo info : mappings.getHandlerMethods().keySet()) {
            for (String pattern : info.getPathPatternsCondition().getPatternValues()) {
                if (!pattern.startsWith("/error")) {
                    info.getMethodsCondition().getMethods().forEach(m -> found.add(m.name() + " " + pattern));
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

    static void assertRefusedOrEmpty(String what, MvcResult result, Target victim) throws Exception {
        int status = result.getResponse().getStatus();
        String body = result.getResponse().getContentAsString();
        boolean refused = status == 403 || status == 404;
        // a read may answer 200 when nothing of another site or organization is in it (empty list, CSV header, own export)
        boolean sawNothing = "GET".equals(result.getRequest().getMethod()) && status == 200
                && !body.contains(victim.booked().toString()) && !body.contains(victim.site());
        assertThat(refused || sawNothing).as(what + " answered " + status + " " + body).isTrue();
    }

    static UUID uuid(int n) {
        return UUID.fromString("00000000-0000-4000-8000-%012d".formatted(n));
    }

    static String snapshot(String site) throws Exception {
        StringBuilder all = new StringBuilder();
        try (Connection c = AppointmentTestDatabase.superuser(URL);
             PreparedStatement s = c.prepareStatement("SELECT row_to_json(x)::text FROM appointment x WHERE site_id = ? ORDER BY 1")) {
            s.setString(1, site);
            try (ResultSet rs = s.executeQuery()) {
                while (rs.next()) {
                    all.append(rs.getString(1)).append('\n');
                }
            }
        }
        assertThat(all).as("site " + site + " has data to protect").contains("BOOKED");
        return all.toString();
    }

    static void resetData() throws Exception {
        try (Connection c = AppointmentTestDatabase.superuser(URL); Statement s = c.createStatement()) {
            s.execute("TRUNCATE appointment CASCADE");
            for (Target t : List.of(A1, A2, B1)) {
                s.execute(("INSERT INTO appointment (id, establishment_id, organization_id, site_id, queue_id, starts_at, reason, status, created_at)"
                        + " VALUES ('%s', '%s', '%s', '%s', 1, TIMESTAMPTZ '2026-12-01 09:30:00+00', 'reason-%s', 'BOOKED', TIMESTAMPTZ '2026-11-21 09:00:00+00')")
                        .formatted(t.booked(), t.site(), t.org(), t.site(), t.site()));
            }
        }
    }
}
