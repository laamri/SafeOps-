package ma.ensa.queueservice.isolation;

import com.jayway.jsonpath.JsonPath;
import ma.ensa.queueservice.FakeEmails;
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
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Step 2C.4: the plan modules of queue-service. Each one refuses an Essentiel organization (403
 * MODULE_LOCKED) and works on Pro; simple statistics and the full export work on every plan.
 */
@SpringBootTest
class QueueModulesTest {

    static final String URL = QueueTestDatabase.create("queue_plan_modules");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> URL);
        registry.add("spring.datasource.username", () -> QueueTestDatabase.APP_USER);
        registry.add("spring.datasource.password", () -> QueueTestDatabase.APP_PASSWORD);
        registry.add("tiko.context.key", () -> QueueTestDatabase.KEY);
    }

    static final List<String> PRO = List.of("MANAGER_ROLE", "TICKET_TRANSFER", "BRANDING", "EXPORT", "REMINDERS", "FULL_STATS");
    static final TenantContext ESSENTIEL_ADMIN = new TenantContext("admin", "", "org-m", "ACTIVE", "ORG_ADMIN", List.of("site-m"), false, List.of());
    static final TenantContext PRO_ADMIN = ESSENTIEL_ADMIN.withModules(PRO);
    static final TenantContext AGENT = new TenantContext("agent", "", "org-m", "ACTIVE", "AGENT", List.of("site-m"), false);
    static final TenantContext OTHER_AGENT = new TenantContext("other-agent", "", "org-m", "ACTIVE", "AGENT", List.of("site-m"), false);

    @Autowired
    WebApplicationContext context;
    @Autowired
    FilterRegistrationBean<TenantContextFilter> tenantContextFilter;

    MockMvc mvc;
    final ContextSigner signer = new ContextSigner(QueueTestDatabase.KEY, Clock.systemUTC(), Duration.ofSeconds(30));
    String today = LocalDate.now(ZoneId.of("Africa/Casablanca")).toString();

    @BeforeEach
    void setUp() throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(tenantContextFilter.getFilter()).build();
        FakeStanding.reset();
        FakeEmails.SENT.clear();
        try (Connection c = QueueTestDatabase.superuser(URL); Statement s = c.createStatement()) {
            s.execute("TRUNCATE ticket, weekly_hours, service_queue, establishment CASCADE");
            s.execute("INSERT INTO establishment (id, organization_id, site_id, active) VALUES ('site-m', 'org-m', 'site-m', true)");
            s.execute("INSERT INTO service_queue (id, establishment_id, organization_id, site_id, name, prefix, avg_service_minutes, counter, last_number, is_open, public_code)"
                    + " VALUES (1, 'site-m', 'org-m', 'site-m', 'Accueil', 'A', 5, 'P1', 0, true, 'qr-accueil'),"
                    + " (2, 'site-m', 'org-m', 'site-m', 'Analyses', 'B', 5, 'P2', 0, true, 'qr-analyses')");
        }
    }

    RequestPostProcessor as(TenantContext caller) {
        return r -> {
            signer.sign(caller, r.getMethod(), r.getRequestURI()).forEach(r::addHeader);
            return r;
        };
    }

    String take(String name, String email) throws Exception {
        String body = "{\"name\":\"" + name + "\"" + (email == null ? "" : ",\"email\":\"" + email + "\"") + "}";
        return JsonPath.read(mvc.perform(post("/api/public/queues/qr-accueil/tickets").contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn().getResponse().getContentAsString(), "$.id");
    }

    static void assertLocked(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus()).isEqualTo(403);
        assertThat(result.getResponse().getContentAsString()).contains("MODULE_LOCKED");
    }

    @Test
    void ticketTransferIsProOnly() throws Exception {
        String ticket = take("Amina", null);
        var transfer = post("/api/tickets/" + ticket + "/transfer").contentType(MediaType.APPLICATION_JSON).content("{\"toQueueId\":2}");
        assertLocked(mvc.perform(transfer.with(as(ESSENTIEL_ADMIN))).andReturn());
        MvcResult moved = mvc.perform(post("/api/tickets/" + ticket + "/transfer").contentType(MediaType.APPLICATION_JSON)
                .content("{\"toQueueId\":2}").with(as(PRO_ADMIN))).andReturn();
        assertThat(moved.getResponse().getStatus()).isEqualTo(200);
        // the ticket left "Accueil" and is last in "Analyses" with that queue's numbering
        String target = mvc.perform(get("/api/queues/2/counter").with(as(PRO_ADMIN))).andReturn().getResponse().getContentAsString();
        assertThat(target).contains("\"code\":\"B-001\"").contains("Amina");
        assertThat(moved.getResponse().getContentAsString()).doesNotContain("Amina");
    }

    @Test
    void theRegularExportIsProOnlyAndTheFullExportIsForEveryPlan() throws Exception {
        take("Youssef", null);
        var export = get("/api/tickets/export").param("siteId", "site-m").param("from", today).param("to", today);
        assertLocked(mvc.perform(export.with(as(ESSENTIEL_ADMIN))).andReturn());
        String csv = mvc.perform(get("/api/tickets/export").param("siteId", "site-m").param("from", today).param("to", today).with(as(PRO_ADMIN)))
                .andReturn().getResponse().getContentAsString();
        assertThat(csv).startsWith("code;queue;status;customer;taken_at;called_at;closed_at").contains("\"A-001\"").contains("\"Youssef\"");
        // full export: every plan, the ORG_ADMIN only
        String full = mvc.perform(get("/api/export/full").with(as(ESSENTIEL_ADMIN))).andReturn().getResponse().getContentAsString();
        assertThat(full).contains("Youssef").contains("\"queues\"").contains("Analyses");
        TenantContext manager = new TenantContext("m", "", "org-m", "ACTIVE", "MANAGER", List.of("site-m"), false, PRO);
        assertThat(mvc.perform(get("/api/export/full").with(as(manager))).andReturn().getResponse().getStatus()).isEqualTo(403);
    }

    @Test
    void simpleStatisticsForEveryPlanFullStatisticsOnPro() throws Exception {
        String first = take("A", null);
        take("B", null);
        mvc.perform(post("/api/queues/1/call-next").with(as(ESSENTIEL_ADMIN)));
        assertThat(mvc.perform(post("/api/queues/1/call-next").with(as(ESSENTIEL_ADMIN)))
                .andReturn().getResponse().getStatus()).isEqualTo(409);
        String departure = "/api/public/tickets/" + first + "/departure";
        assertThat(mvc.perform(post(departure)).andReturn().getResponse().getStatus()).isEqualTo(409);
        mvc.perform(post("/api/tickets/" + first + "/start").with(as(AGENT)));
        String completion = "/api/tickets/" + first + "/served";
        assertThat(mvc.perform(post(completion).with(as(ESSENTIEL_ADMIN))).andReturn().getResponse().getStatus()).isEqualTo(403);
        assertThat(mvc.perform(post(completion).with(as(OTHER_AGENT))).andReturn().getResponse().getStatus()).isEqualTo(403);
        var completed = mvc.perform(post("/api/tickets/" + first + "/served").with(as(AGENT)))
                .andReturn().getResponse();
        assertThat(completed.getStatus()).isEqualTo(200);
        assertThat(JsonPath.<String>read(completed.getContentAsString(), "$.current.code")).isEqualTo("A-002");
        var confirmed = mvc.perform(post(departure)).andReturn().getResponse();
        assertThat(confirmed.getStatus()).isEqualTo(200);
        String departedAt = JsonPath.read(confirmed.getContentAsString(), "$.departedAt");
        assertThat(departedAt).isNotBlank();
        String repeated = mvc.perform(post(departure)).andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<String>read(repeated, "$.departedAt")).isEqualTo(departedAt);
        String simple = mvc.perform(get("/api/stats").param("siteId", "site-m").with(as(ESSENTIEL_ADMIN))).andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<Integer>read(simple, "$.ticketsToday")).isEqualTo(2);
        assertThat(JsonPath.<Integer>read(simple, "$.servedToday")).isEqualTo(1);
        assertLocked(mvc.perform(get("/api/stats/full").param("siteId", "site-m").param("from", today).param("to", today).with(as(ESSENTIEL_ADMIN))).andReturn());
        String full = mvc.perform(get("/api/stats/full").param("siteId", "site-m").param("from", today).param("to", today).with(as(PRO_ADMIN)))
                .andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<Integer>read(full, "$.days[0].tickets")).isEqualTo(2);
        assertThat(JsonPath.<Integer>read(full, "$.queues[0].served")).isEqualTo(1);
    }

    @Test
    void bientotVotreTourIsSentOnceOnProAndNeverOnEssentiel() throws Exception {
        String first = take("Un", "un@client.test");
        take("Deux", "deux@client.test");
        take("Trois", "trois@client.test");
        take("Quatre", "quatre@client.test");
        take("Cinq", null);
        // Essentiel: no e-mail at all
        mvc.perform(post("/api/queues/1/call-next").with(as(ESSENTIEL_ADMIN)));
        assertThat(FakeEmails.SENT).hasSize(1);
        assertThat(FakeEmails.SENT.getFirst().recipient()).isEqualTo("un@client.test");
        FakeEmails.SENT.clear();
        mvc.perform(post("/api/tickets/" + first + "/start").with(as(AGENT)));
        // Pro: finishing the first ticket calls the second and notifies those waiting behind it.
        mvc.perform(post("/api/tickets/" + first + "/served").with(as(AGENT.withModules(PRO))));
        assertThat(FakeEmails.SENT).extracting(FakeEmails.Sent::recipient)
                .containsExactlyInAnyOrder("un@client.test", "deux@client.test", "trois@client.test", "quatre@client.test");
        mvc.perform(post("/api/queues/1/call-next").with(as(PRO_ADMIN)));
        assertThat(FakeEmails.SENT).hasSize(4);
        assertThat(FakeEmails.SENT).allMatch(message -> message.organizationId().equals("org-m"));
    }
}
