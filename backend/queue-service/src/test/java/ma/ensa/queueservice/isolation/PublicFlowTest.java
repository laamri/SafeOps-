package ma.ensa.queueservice.isolation;

import com.jayway.jsonpath.JsonPath;
import ma.ensa.queueservice.FakeStanding;
import ma.ensa.tiko.context.ContextHeaders;
import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.PublicTokens;
import ma.ensa.tiko.context.RateLimiter;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextFilter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Step 2D.1: the customer's side. Codes and tokens cannot be guessed, a customer of one
 * organization never reaches another, and the anti-abuse limits hold (set low here on purpose).
 */
@SpringBootTest(properties = {"tiko.public.tickets-per-ip=3", "tiko.public.active-tickets-per-device=2",
        "tiko.public.tickets-per-queue-per-minute=6", "tiko.public.reads-per-ip-per-minute=40"})
class PublicFlowTest {

    static final String URL = QueueTestDatabase.create("queue_public_flow");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> URL);
        registry.add("spring.datasource.username", () -> QueueTestDatabase.APP_USER);
        registry.add("spring.datasource.password", () -> QueueTestDatabase.APP_PASSWORD);
        registry.add("tiko.context.key", () -> QueueTestDatabase.KEY);
    }

    static final TenantContext ADMIN_A = new TenantContext("admin-a", "", "org-a", "ACTIVE", "ORG_ADMIN", List.of("site-a"), false);

    @Autowired
    WebApplicationContext context;
    @Autowired
    FilterRegistrationBean<TenantContextFilter> tenantContextFilter;
    @Autowired
    RateLimiter limits;

    MockMvc mvc;
    final ContextSigner signer = new ContextSigner(QueueTestDatabase.KEY, Clock.systemUTC(), Duration.ofSeconds(30));

    @BeforeEach
    void setUp() throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(tenantContextFilter.getFilter()).build();
        FakeStanding.reset();
        limits.clear();
        try (Connection c = QueueTestDatabase.superuser(URL); Statement s = c.createStatement()) {
            s.execute("TRUNCATE ticket, weekly_hours, service_queue, establishment");
            for (String[] o : new String[][]{{"org-a", "site-a"}, {"org-b", "site-b"}}) {
                s.execute("INSERT INTO establishment (id, organization_id, site_id, active) VALUES ('%s', '%s', '%s', true)".formatted(o[1], o[0], o[1]));
                s.execute(("INSERT INTO service_queue (establishment_id, organization_id, site_id, name, prefix, avg_service_minutes, counter, last_number, is_open, public_code)"
                        + " VALUES ('%s', '%s', '%s', 'Accueil %s', 'A', 5, 'P1', 0, true, 'qr-%s')").formatted(o[1], o[0], o[1], o[0], o[0]));
            }
        }
    }

    RequestPostProcessor signedAs(TenantContext caller) {
        return r -> {
            signer.sign(caller, r.getMethod(), r.getRequestURI()).forEach(r::addHeader);
            return r;
        };
    }

    static MockHttpServletRequestBuilder taking(String code, String ip, String device) {
        MockHttpServletRequestBuilder request = post("/api/public/queues/" + code + "/tickets").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Client\"}").header(ContextHeaders.CLIENT_IP, ip);
        return device == null ? request : request.header("X-Tiko-Device", device);
    }

    String token(MvcResult taken) throws Exception {
        assertThat(taken.getResponse().getStatus()).as(taken.getResponse().getContentAsString()).isEqualTo(201);
        return JsonPath.read(taken.getResponse().getContentAsString(), "$.token");
    }

    static String single(String sql) throws Exception {
        try (Connection c = QueueTestDatabase.superuser(URL); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    // ---------------------------------------------------------------- guessing

    @Test
    void newQueueCodesAreLongRandomAndUnique() throws Exception {
        Set<String> codes = new HashSet<>();
        for (int i = 0; i < 5; i++) {
            String created = mvc.perform(post("/api/queues").with(signedAs(ADMIN_A)).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"siteId\":\"site-a\",\"name\":\"File " + i + "\",\"prefix\":\"" + (char) ('B' + i) + "\",\"counter\":\"P\",\"avgServiceMinutes\":5}"))
                    .andReturn().getResponse().getContentAsString();
            String code = JsonPath.read(created, "$.publicCode");
            assertThat(code).matches("[a-hjkmnp-z2-9]{20}");
            codes.add(code);
        }
        assertThat(codes).hasSize(5);
    }

    @Test
    void guessedCodesAndTokensFindNothing() throws Exception {
        String token = token(mvc.perform(taking("qr-org-a", "198.51.100.1", "d1")).andReturn());
        assertThat(PublicTokens.wellFormed(token)).isTrue();
        // only the hash is stored, never the token
        assertThat(single("SELECT tracking_hash FROM ticket")).isEqualTo(PublicTokens.hash(token));
        assertThat(single("SELECT count(*) FROM ticket WHERE strpos(row(ticket.*)::text, '" + token + "') > 0")).isEqualTo("0");
        assertThat(mvc.perform(get("/api/public/tickets/" + token).header(ContextHeaders.CLIENT_IP, "198.51.100.1")).andReturn().getResponse().getStatus()).isEqualTo(200);

        String almost = token.substring(0, 42) + (token.charAt(42) == 'A' ? 'B' : 'A');
        String id = single("SELECT id FROM ticket");
        for (String guess : List.of(almost, PublicTokens.newToken(), id, token.substring(1), token + "x", PublicTokens.hash(token))) {
            MvcResult result = mvc.perform(get("/api/public/tickets/" + guess).header(ContextHeaders.CLIENT_IP, "198.51.100.2")).andReturn();
            assertThat(result.getResponse().getStatus()).as(guess).isIn(400, 404);
            assertThat(result.getResponse().getContentAsString()).doesNotContain("Client").doesNotContain("A-001");
            assertThat(mvc.perform(post("/api/public/tickets/" + guess + "/cancel").header(ContextHeaders.CLIENT_IP, "198.51.100.2"))
                    .andReturn().getResponse().getStatus()).as(guess).isIn(400, 404);
        }
        for (String code : List.of("QR-ORG-A", "qr-org-", "qr-org-c", "x".repeat(33))) {
            assertThat(mvc.perform(get("/api/public/queues/" + code).header(ContextHeaders.CLIENT_IP, "198.51.100.3")).andReturn().getResponse().getStatus())
                    .as(code).isEqualTo(404);
        }
        assertThat(single("SELECT status FROM ticket")).isEqualTo("WAITING");
    }

    // ---------------------------------------------------------------- isolation

    @Test
    void aCustomerOfOneOrganizationNeverReachesAnother() throws Exception {
        String tokenA = token(mvc.perform(taking("qr-org-a", "198.51.100.10", "a")).andReturn());
        String tokenB = token(mvc.perform(taking("qr-org-b", "198.51.100.11", "b")).andReturn());
        String a = mvc.perform(get("/api/public/tickets/" + tokenA).header(ContextHeaders.CLIENT_IP, "198.51.100.10")).andReturn().getResponse().getContentAsString();
        assertThat(a).contains("Accueil org-a").contains("Site site-a").doesNotContain("org-b").doesNotContain("site-b");
        assertThat(a).as("never the organization or site ids, never the ticket id").doesNotContain("\"org-a\"").doesNotContain(single("SELECT id FROM ticket WHERE organization_id = 'org-a'"));
        String queueA = mvc.perform(get("/api/public/queues/qr-org-a").header(ContextHeaders.CLIENT_IP, "198.51.100.10")).andReturn().getResponse().getContentAsString();
        assertThat(queueA).contains("\"waiting\":1").doesNotContain("org-b");
        // cancelling with B's token touches B's ticket only
        mvc.perform(post("/api/public/tickets/" + tokenB + "/cancel").header(ContextHeaders.CLIENT_IP, "198.51.100.11"));
        assertThat(single("SELECT status FROM ticket WHERE organization_id = 'org-a'")).isEqualTo("WAITING");
        assertThat(single("SELECT status FROM ticket WHERE organization_id = 'org-b'")).isEqualTo("CANCELLED");
    }

    @Test
    void onlyAppointmentServiceResolvesACodeForBooking() throws Exception {
        assertThat(mvc.perform(get("/internal/public-queues/qr-org-a")).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mvc.perform(get("/internal/public-queues/qr-org-a").with(signedAs(ADMIN_A))).andReturn().getResponse().getStatus()).isEqualTo(403);
        String resolved = mvc.perform(get("/internal/public-queues/qr-org-a").with(signedAs(TenantContext.service("appointment-service"))))
                .andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<String>read(resolved, "$.organizationId")).isEqualTo("org-a");
        assertThat(JsonPath.<String>read(resolved, "$.siteId")).isEqualTo("site-a");
        assertThat(mvc.perform(get("/internal/public-queues/qr-org-c").with(signedAs(TenantContext.service("appointment-service"))))
                .andReturn().getResponse().getStatus()).isEqualTo(404);
    }

    // ---------------------------------------------------------------- anti-abuse

    @Test
    void ticketsPerIpAreLimited() throws Exception {
        for (int i = 0; i < 3; i++) {
            token(mvc.perform(taking("qr-org-a", "203.0.113.5", "device-" + i)).andReturn());
        }
        MvcResult fourth = mvc.perform(taking("qr-org-a", "203.0.113.5", "device-9")).andReturn();
        assertThat(fourth.getResponse().getStatus()).isEqualTo(429);
        assertThat(fourth.getResponse().getContentAsString()).contains("RATE_LIMITED");
        // another client is not affected
        token(mvc.perform(taking("qr-org-a", "203.0.113.6", "other")).andReturn());
        assertThat(single("SELECT count(*) FROM ticket")).isEqualTo("4");
    }

    @Test
    void oneDeviceHoldsAtMostTwoActiveTicketsPerQueue() throws Exception {
        String first = token(mvc.perform(taking("qr-org-a", "203.0.113.20", "phone-1")).andReturn());
        token(mvc.perform(taking("qr-org-a", "203.0.113.21", "phone-1")).andReturn());
        MvcResult third = mvc.perform(taking("qr-org-a", "203.0.113.22", "phone-1")).andReturn();
        assertThat(third.getResponse().getStatus()).isEqualTo(429);
        assertThat(third.getResponse().getContentAsString()).contains("TOO_MANY_TICKETS");
        // a cancelled ticket frees a place
        mvc.perform(post("/api/public/tickets/" + first + "/cancel").header(ContextHeaders.CLIENT_IP, "203.0.113.20"));
        token(mvc.perform(taking("qr-org-a", "203.0.113.23", "phone-1")).andReturn());
        // without a device id, the IP stands for the device
        token(mvc.perform(taking("qr-org-b", "203.0.113.30", null)).andReturn());
        token(mvc.perform(taking("qr-org-b", "203.0.113.30", null)).andReturn());
        assertThat(mvc.perform(taking("qr-org-b", "203.0.113.30", null)).andReturn().getResponse().getStatus()).isEqualTo(429);
    }

    @Test
    void ticketsPerQueueAreLimitedAndReadsPerIpToo() throws Exception {
        for (int i = 0; i < 6; i++) {
            token(mvc.perform(taking("qr-org-a", "192.0.2." + i, "d" + i)).andReturn());
        }
        assertThat(mvc.perform(taking("qr-org-a", "192.0.2.99", "d99")).andReturn().getResponse().getStatus()).isEqualTo(429);
        assertThat(mvc.perform(taking("qr-org-b", "192.0.2.99", "d99")).andReturn().getResponse().getStatus()).isEqualTo(201);
        // polling a token or probing codes from one IP: 40 reads a minute
        int refused = 0;
        for (int i = 0; i < 45; i++) {
            if (mvc.perform(get("/api/public/queues/qr-org-a").header(ContextHeaders.CLIENT_IP, "192.0.2.200")).andReturn().getResponse().getStatus() == 429) {
                refused++;
            }
        }
        assertThat(refused).isEqualTo(5);
    }
}
