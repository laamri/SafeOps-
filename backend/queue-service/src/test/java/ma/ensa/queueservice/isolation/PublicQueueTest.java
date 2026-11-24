package ma.ensa.queueservice.isolation;

import com.jayway.jsonpath.JsonPath;
import ma.ensa.queueservice.FakeStanding;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Step 2B.6: a ticket is created only if the organization's REAL status (asked from
 * platform-service at that moment) allows it, whatever any token or context says. Suspended:
 * no new ticket, existing tickets read-only, staff writes refused, and the customer gets a
 * neutral message that never mentions billing.
 */
@SpringBootTest
class PublicQueueTest {

    static final String URL = QueueTestDatabase.create("queue_public");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> URL);
        registry.add("spring.datasource.username", () -> QueueTestDatabase.APP_USER);
        registry.add("spring.datasource.password", () -> QueueTestDatabase.APP_PASSWORD);
        registry.add("tiko.context.key", () -> QueueTestDatabase.KEY);
    }

    @Autowired
    WebApplicationContext context;
    @Autowired
    FilterRegistrationBean<TenantContextFilter> tenantContextFilter;

    MockMvc mvc;
    final ContextSigner signer = new ContextSigner(QueueTestDatabase.KEY, Clock.systemUTC(), Duration.ofSeconds(30));

    @BeforeEach
    void setUp() throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(tenantContextFilter.getFilter()).build();
        FakeStanding.reset();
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

    MvcResult take(String code) throws Exception {
        return mvc.perform(post("/api/public/queues/" + code + "/tickets").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Amina\"}")).andReturn();
    }

    static long tickets(String org) throws Exception {
        try (Connection c = QueueTestDatabase.superuser(URL); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT count(*) FROM ticket WHERE organization_id = '" + org + "'")) {
            rs.next();
            return rs.getLong(1);
        }
    }

    /** No word of the answer may tell a customer why: never billing, payment or status. */
    static void assertNeutral(MvcResult result) throws Exception {
        String body = result.getResponse().getContentAsString().toLowerCase();
        assertThat(result.getResponse().getStatus()).isEqualTo(503);
        assertThat(JsonPath.<String>read(result.getResponse().getContentAsString(), "$.code")).isEqualTo("UNAVAILABLE");
        assertThat(JsonPath.<java.util.Map<String, Object>>read(result.getResponse().getContentAsString(), "$").keySet()).containsExactlyInAnyOrder("code", "status");
        for (String word : List.of("suspend", "paiement", "payment", "billing", "factur", "invoice", "past_due", "cancel", "status\":\"")) {
            assertThat(body).doesNotContain(word);
        }
    }

    @Test
    void anActiveOrLateOrganizationTakesTickets() throws Exception {
        MvcResult taken = take("qr-org-a");
        assertThat(taken.getResponse().getStatus()).isEqualTo(201);
        assertThat(JsonPath.<String>read(taken.getResponse().getContentAsString(), "$.code")).isEqualTo("A-001");
        FakeStanding.STATUS.put("org-a", "PAST_DUE"); // a late payment keeps full access
        assertThat(take("qr-org-a").getResponse().getStatus()).isEqualTo(201);
        assertThat(mvc.perform(get("/api/public/queues/qr-org-a")).andReturn().getResponse().getContentAsString()).contains("\"state\":\"OPEN\"");
    }

    @Test
    void aSuspendedOrganizationTakesNoTicketAndTheCustomerIsNotToldWhy() throws Exception {
        String id = JsonPath.read(take("qr-org-a").getResponse().getContentAsString(), "$.token");
        for (String status : List.of("SUSPENDED", "CANCELLED", "PENDING_PAYMENT")) {
            FakeStanding.STATUS.put("org-a", status);
            MvcResult refused = take("qr-org-a");
            assertThat(refused.getResponse().getStatus()).as(status).isEqualTo(503);
            assertNeutral(refused);
            assertThat(mvc.perform(get("/api/public/queues/qr-org-a")).andReturn().getResponse().getContentAsString())
                    .contains("\"state\":\"UNAVAILABLE\"").doesNotContain("Accueil").doesNotContain("Site ").doesNotContain(status);
            // the existing ticket can be followed, not changed
            String ticket = mvc.perform(get("/api/public/tickets/" + id)).andReturn().getResponse().getContentAsString();
            assertThat(ticket).contains("\"readOnly\":true").contains("\"status\":\"WAITING\"");
            assertNeutral(mvc.perform(post("/api/public/tickets/" + id + "/cancel")).andReturn());
        }
        assertThat(tickets("org-a")).isEqualTo(1);
        // the other organization is not affected
        assertThat(take("qr-org-b").getResponse().getStatus()).isEqualTo(201);
    }

    /** The number comes from the queue row locked for update: no two customers get the same one. */
    @Test
    void customersTakingTicketsAtTheSameMomentGetDifferentNumbers() throws Exception {
        int customers = 24;
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(customers);
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        List<java.util.concurrent.Future<MvcResult>> taken = new java.util.ArrayList<>();
        for (int i = 0; i < customers; i++) {
            String device = "phone-" + i;
            taken.add(pool.submit(() -> {
                start.await();
                return mvc.perform(post("/api/public/queues/qr-org-a/tickets").contentType(MediaType.APPLICATION_JSON).content("{}")
                        .header("X-Tiko-Device", device).header(ma.ensa.tiko.context.ContextHeaders.CLIENT_IP, "10.9.0." + device.length())).andReturn();
            }));
        }
        start.countDown();
        java.util.Set<String> codes = new java.util.HashSet<>();
        for (java.util.concurrent.Future<MvcResult> f : taken) {
            MvcResult result = f.get(60, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(201);
            codes.add(JsonPath.read(result.getResponse().getContentAsString(), "$.code"));
        }
        pool.shutdown();
        assertThat(codes).hasSize(customers);
        try (Connection c = QueueTestDatabase.superuser(URL); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT count(DISTINCT number), max(number), (SELECT last_number FROM service_queue WHERE organization_id = 'org-a') FROM ticket WHERE organization_id = 'org-a'")) {
            rs.next();
            assertThat(rs.getInt(1)).isEqualTo(customers);
            assertThat(rs.getInt(2)).isEqualTo(customers);
            assertThat(rs.getInt(3)).isEqualTo(customers);
        }
    }

    @Test
    void theRealStatusWinsOverAValidTokenThatSaysActive() throws Exception {
        FakeStanding.STATUS.put("org-a", "SUSPENDED");
        // a staff member whose signed context still says ACTIVE (status of when the token was issued)
        TenantContext stale = new TenantContext("admin-a", "", "org-a", "ACTIVE", "ORG_ADMIN", List.of("site-a"), false);
        MvcResult refused = mvc.perform(post("/api/public/queues/qr-org-a/tickets").with(signedAs(stale))
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn();
        assertThat(refused.getResponse().getStatus()).isEqualTo(503);
        assertThat(tickets("org-a")).isZero();
    }

    @Test
    void aReadOnlySiteOrAnUnreachablePlatformTakesNoTicket() throws Exception {
        FakeStanding.READ_ONLY_SITES.put("site-a", true);
        assertNeutral(take("qr-org-a"));
        FakeStanding.reset();
        FakeStanding.STATUS.put("org-a", "DOWN");
        assertNeutral(take("qr-org-a"));
        assertThat(tickets("org-a")).isZero();
    }

    @Test
    void suspendedStaffAreBlockedFromWritingAndReadExistingTicketsOnly() throws Exception {
        take("qr-org-a");
        long queue;
        try (Connection c = QueueTestDatabase.superuser(URL); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT id FROM service_queue WHERE organization_id = 'org-a'")) {
            rs.next();
            queue = rs.getLong(1);
        }
        // the gateway resolves the status from the platform on every request: SUSPENDED now
        TenantContext agent = new TenantContext("agent-a", "", "org-a", "SUSPENDED", "AGENT", List.of("site-a"), false);
        MvcResult call = mvc.perform(post("/api/queues/" + queue + "/call-next").with(signedAs(agent))).andReturn();
        assertThat(call.getResponse().getStatus()).isEqualTo(403);
        assertThat(call.getResponse().getContentAsString()).contains("ORG_SUSPENDED");
        assertThat(mvc.perform(get("/api/queues/" + queue + "/counter").with(signedAs(agent))).andReturn().getResponse().getStatus()).isEqualTo(200);
    }

    @Autowired
    ma.ensa.tiko.messaging.InMemoryMessageBus bus;
    @Autowired
    ma.ensa.tiko.messaging.OutboxRelay relay;

    /** Phase 3: the purge is asked through the broker, once per event, for that organization only. */
    @Test
    void aPurgeRequestRemovesThatOrganizationOnlyOnceAndConfirms() throws Exception {
        take("qr-org-a");
        take("qr-org-b");
        relay.drain();
        bus.reset();
        // a published customer e-mail request of each organization is still in the outbox (kept a day)
        try (Connection c = QueueTestDatabase.superuser(URL); Statement s = c.createStatement()) {
            s.execute("INSERT INTO event_outbox (id, type, version, organization_id, occurred_at, payload, created_at, published_at, attempts) VALUES (gen_random_uuid(), 'EmailRequested', 2, 'org-a', now(), '{\"recipient\":\"client@a.test\"}', now(), now(), 1), (gen_random_uuid(), 'EmailRequested', 2, 'org-b', now(), '{\"recipient\":\"client@b.test\"}', now(), now(), 1)");
        }
        ma.ensa.tiko.messaging.EventEnvelope request = ma.ensa.tiko.messaging.EventEnvelope.of(
                ma.ensa.tiko.messaging.EventTypes.ORGANIZATION_PURGE_REQUESTED, 1, "org-a", java.util.Map.of(), Clock.systemUTC());
        bus.publish(request);
        bus.redeliver(request); // at least once: delivered twice
        bus.pump(relay);
        assertThat(tickets("org-a")).isZero();
        assertThat(tickets("org-b")).isEqualTo(1);
        assertThat(bus.published(ma.ensa.tiko.messaging.EventTypes.ORGANIZATION_PURGED)).singleElement().satisfies(e -> {
            assertThat(e.organizationId()).isEqualTo("org-a");
            assertThat(e.text("service")).isEqualTo("queue-service");
            assertThat(e.payload().get("deleted").toString()).contains("tickets=1");
        });
        // the old HTTP path is gone
        assertThat(mvc.perform(post("/internal/organizations/org-a/purge").with(signedAs(TenantContext.service("platform-service"))))
                .andReturn().getResponse().getStatus()).isEqualTo(404);
        // the organization's published events are gone from the outbox, the other organization's stay
        try (Connection c = QueueTestDatabase.superuser(URL); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT count(*) FILTER (WHERE organization_id = 'org-a' AND type <> 'OrganizationPurged'), count(*) FILTER (WHERE organization_id = 'org-b') FROM event_outbox WHERE published_at IS NOT NULL")) {
            rs.next();
            assertThat(rs.getLong(1)).as("org-a's published events purged (its purge confirmation remains)").isZero();
            assertThat(rs.getLong(2)).as("org-b's untouched").isEqualTo(1);
        }
    }

    /** Phase 3: a ticket never waits for the broker; the events it causes wait in the outbox. */
    @Test
    void ticketsAndStaffActionsWorkWhileTheBrokerIsDownTheirEventsFlowAfterwards() throws Exception {
        relay.drain();
        bus.reset();
        bus.setDown(true);
        assertThat(take("qr-org-a").getResponse().getStatus()).isEqualTo(201);
        TenantContext admin = new TenantContext("admin-a", "admin@org-a.test", "org-a", "ACTIVE", "ORG_ADMIN", List.of("site-a"), false);
        assertThat(mvc.perform(post("/api/queues").with(signedAs(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"siteId\":\"site-a\",\"name\":\"Analyses\",\"prefix\":\"B\",\"counter\":\"P2\",\"avgServiceMinutes\":5}"))
                .andReturn().getResponse().getStatus()).isEqualTo(201);
        assertThat(relay.drain()).isZero();
        assertThat(relay.waiting()).isEqualTo(1);
        bus.setDown(false);
        bus.pump(relay);
        assertThat(bus.published(ma.ensa.tiko.messaging.EventTypes.AUDIT_RECORDED)).singleElement().satisfies(e -> {
            assertThat(e.organizationId()).isEqualTo("org-a");
            assertThat(e.text("code")).isEqualTo("QUEUE_CREATED");
            assertThat(e.text("actor")).isEqualTo("admin@org-a.test");
            assertThat(e.text("detail")).isEqualTo("Analyses (B)");
        });
    }

    /** Phase 3: the consumer dies after purging, before acknowledging: delivered again, purged and confirmed once. */
    @Test
    void aPurgeConsumerThatCrashesBeforeAcknowledgingPurgesOnce() throws Exception {
        take("qr-org-a");
        relay.drain();
        bus.reset();
        bus.crashAfterHandling(ma.ensa.queueservice.messaging.PurgeConsumer.QUEUE, 1);
        bus.publish(ma.ensa.tiko.messaging.EventEnvelope.of(ma.ensa.tiko.messaging.EventTypes.ORGANIZATION_PURGE_REQUESTED, 1, "org-a",
                java.util.Map.of(), Clock.systemUTC()));
        bus.pump(relay);
        assertThat(tickets("org-a")).isZero();
        assertThat(bus.published(ma.ensa.tiko.messaging.EventTypes.ORGANIZATION_PURGED)).hasSize(1);
    }
}
