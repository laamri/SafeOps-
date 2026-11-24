package ma.ensa.appointmentservice.isolation;

import ma.ensa.appointmentservice.FakeStanding;
import ma.ensa.tiko.context.ContextSigner;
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
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Step 2B.6, the known gap closed: an appointment on a SUSPENDED organization is refused, even
 * when the caller's token and signed context still say ACTIVE - the REAL status is asked from
 * platform-service at the moment of the booking.
 */
@SpringBootTest
class AppointmentStandingTest {

    static final String URL = AppointmentTestDatabase.create("appointments_standing");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> URL);
        registry.add("spring.datasource.username", () -> AppointmentTestDatabase.APP_USER);
        registry.add("spring.datasource.password", () -> AppointmentTestDatabase.APP_PASSWORD);
        registry.add("tiko.context.key", () -> AppointmentTestDatabase.KEY);
    }

    /** The token was issued while ACTIVE; the gateway context says ACTIVE too. */
    static final TenantContext AGENT = new TenantContext("agent-a", "", "org-a", "ACTIVE", "AGENT", List.of("site-a"), false);

    @Autowired
    WebApplicationContext context;
    @Autowired
    FilterRegistrationBean<TenantContextFilter> tenantContextFilter;

    MockMvc mvc;
    final ContextSigner signer = new ContextSigner(AppointmentTestDatabase.KEY, Clock.systemUTC(), Duration.ofSeconds(30));

    @BeforeEach
    void setUp() throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(tenantContextFilter.getFilter()).build();
        FakeStanding.reset();
        try (Connection c = AppointmentTestDatabase.superuser(URL); Statement s = c.createStatement()) {
            s.execute("TRUNCATE appointment");
        }
    }

    RequestPostProcessor signedAs(TenantContext caller) {
        return r -> {
            signer.sign(caller, r.getMethod(), r.getRequestURI()).forEach(r::addHeader);
            return r;
        };
    }

    MvcResult book() throws Exception {
        return mvc.perform(post("/api/appointments").with(signedAs(AGENT)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"siteId\":\"site-a\",\"queueId\":1,\"startsAt\":\"2030-01-07T09:00:00Z\",\"reason\":\"Analyse\",\"customerName\":\"Youssef\"}"))
                .andReturn();
    }

    static long appointments() throws Exception {
        try (Connection c = AppointmentTestDatabase.superuser(URL); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT count(*) FROM appointment")) {
            rs.next();
            return rs.getLong(1);
        }
    }

    @Test
    void anActiveOrLateOrganizationBooks() throws Exception {
        assertThat(book().getResponse().getStatus()).isEqualTo(201);
        FakeStanding.STATUS.put("org-a", "PAST_DUE");
        assertThat(book().getResponse().getStatus()).isEqualTo(201);
        assertThat(appointments()).isEqualTo(2);
    }

    @Test
    void aSuspendedOrganizationBooksNothingEvenWithAValidToken() throws Exception {
        FakeStanding.STATUS.put("org-a", "SUSPENDED");
        MvcResult refused = book();
        assertThat(refused.getResponse().getStatus()).isEqualTo(403);
        assertThat(refused.getResponse().getContentAsString()).contains("ORG_SUSPENDED");
        for (String status : List.of("CANCELLED", "PENDING_PAYMENT")) {
            FakeStanding.STATUS.put("org-a", status);
            assertThat(book().getResponse().getContentAsString()).as(status).contains("ORG_NOT_ACTIVE");
        }
        assertThat(appointments()).isZero();
    }

    @Test
    void aReadOnlySiteOrAnUnreachablePlatformBooksNothing() throws Exception {
        FakeStanding.READ_ONLY_SITES.put("site-a", true);
        assertThat(book().getResponse().getContentAsString()).contains("READ_ONLY");
        FakeStanding.reset();
        FakeStanding.STATUS.put("org-a", "DOWN");
        MvcResult down = book();
        assertThat(down.getResponse().getStatus()).isEqualTo(503);
        assertThat(appointments()).isZero();
    }

    @Autowired
    ma.ensa.tiko.messaging.InMemoryMessageBus bus;
    @Autowired
    ma.ensa.tiko.messaging.OutboxRelay relay;

    @Test
    void onlyThePlatformPurgesAndOnlyThatOrganization() throws Exception {
        book();
        try (Connection c = AppointmentTestDatabase.superuser(URL); Statement s = c.createStatement()) {
            s.execute("INSERT INTO appointment (id, establishment_id, organization_id, site_id, queue_id, starts_at, reason, status, created_at)"
                    + " VALUES (gen_random_uuid(), 'site-b', 'org-b', 'site-b', 1, now(), 'b', 'BOOKED', now())");
        }
        // phase 3: asked through the broker (delivered twice: purged once), the HTTP path is gone
        relay.drain();
        bus.reset();
        try (Connection c = AppointmentTestDatabase.superuser(URL); Statement s = c.createStatement()) {
            s.execute("INSERT INTO event_outbox (id, type, version, organization_id, occurred_at, payload, created_at, published_at, attempts) VALUES (gen_random_uuid(), 'EmailRequested', 2, 'org-a', now(), '{\"recipient\":\"client@a.test\"}', now(), now(), 1), (gen_random_uuid(), 'EmailRequested', 2, 'org-b', now(), '{\"recipient\":\"client@b.test\"}', now(), now(), 1)");
        }
        ma.ensa.tiko.messaging.EventEnvelope request = ma.ensa.tiko.messaging.EventEnvelope.of(
                ma.ensa.tiko.messaging.EventTypes.ORGANIZATION_PURGE_REQUESTED, 1, "org-a", java.util.Map.of(), java.time.Clock.systemUTC());
        bus.publish(request);
        bus.redeliver(request);
        bus.pump(relay);
        assertThat(appointments()).isEqualTo(1);
        assertThat(bus.published(ma.ensa.tiko.messaging.EventTypes.ORGANIZATION_PURGED)).singleElement()
                .satisfies(e -> assertThat(e.payload().get("deleted").toString()).contains("appointments=1"));
        assertThat(mvc.perform(post("/internal/organizations/org-a/purge").with(signedAs(TenantContext.service("platform-service"))))
                .andReturn().getResponse().getStatus()).isEqualTo(404);
        try (Connection c = AppointmentTestDatabase.superuser(URL); Statement s = c.createStatement();
             java.sql.ResultSet rs = s.executeQuery("SELECT count(*) FILTER (WHERE organization_id = 'org-a' AND type <> 'OrganizationPurged'), count(*) FILTER (WHERE organization_id = 'org-b') FROM event_outbox WHERE published_at IS NOT NULL")) {
            rs.next();
            assertThat(rs.getLong(1)).as("org-a's published events purged (its purge confirmation remains)").isZero();
            assertThat(rs.getLong(2)).as("org-b's untouched").isEqualTo(1);
        }
    }
}
