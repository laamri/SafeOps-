package ma.ensa.appointmentservice.isolation;

import ma.ensa.appointmentservice.FakeEmails;
import ma.ensa.appointmentservice.FakeStanding;
import ma.ensa.appointmentservice.domain.ReminderJob;
import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextFilter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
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
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * Step 2C.4: the plan modules of appointment-service. Regular export (EXPORT) and reminder
 * e-mails (REMINDERS) on Pro only; the full export on every plan.
 */
@SpringBootTest
class AppointmentModulesTest {

    static final String URL = AppointmentTestDatabase.create("appointments_modules");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> URL);
        registry.add("spring.datasource.username", () -> AppointmentTestDatabase.APP_USER);
        registry.add("spring.datasource.password", () -> AppointmentTestDatabase.APP_PASSWORD);
        registry.add("tiko.context.key", () -> AppointmentTestDatabase.KEY);
    }

    static final List<String> PRO = List.of("MANAGER_ROLE", "TICKET_TRANSFER", "BRANDING", "EXPORT", "REMINDERS", "FULL_STATS");
    static final Instant NOW = Instant.parse("2026-11-22T09:00:00Z");

    @Autowired
    FakeEmails emails;
    @Autowired
    WebApplicationContext context;
    @Autowired
    FilterRegistrationBean<TenantContextFilter> tenantContextFilter;
    @Autowired
    ReminderJob reminders;

    MockMvc mvc;
    final ContextSigner signer = new ContextSigner(AppointmentTestDatabase.KEY, Clock.systemUTC(), Duration.ofSeconds(30));

    @BeforeEach
    void setUp() throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(tenantContextFilter.getFilter()).build();
        FakeStanding.reset();
        emails.clear();
        try (Connection c = AppointmentTestDatabase.superuser(URL); Statement s = c.createStatement()) {
            s.execute("TRUNCATE appointment");
            for (String[] o : new String[][]{{"org-pro", "site-p"}, {"org-ess", "site-e"}}) {
                // tomorrow morning (within 24h), in 2 days (too early to remind), and one without e-mail
                s.execute(("INSERT INTO appointment (id, establishment_id, organization_id, site_id, queue_id, starts_at, reason, status, created_at, customer_name, customer_email) VALUES"
                        + " (gen_random_uuid(), '%2$s', '%1$s', '%2$s', 1, TIMESTAMPTZ '2026-11-23 08:00:00+00', 'Analyse', 'BOOKED', now(), 'Salma', 'salma@%1$s.test'),"
                        + " (gen_random_uuid(), '%2$s', '%1$s', '%2$s', 1, TIMESTAMPTZ '2026-11-24 10:00:00+00', 'Contrôle', 'BOOKED', now(), 'Omar', 'omar@%1$s.test'),"
                        + " (gen_random_uuid(), '%2$s', '%1$s', '%2$s', 1, TIMESTAMPTZ '2026-11-22 15:00:00+00', 'Visite', 'BOOKED', now(), 'Nora', NULL)").formatted(o[0], o[1]));
            }
        }
        FakeStanding.MODULES.put("org-pro", PRO);
    }

    RequestPostProcessor as(TenantContext caller) {
        return r -> {
            signer.sign(caller, r.getMethod(), r.getRequestURI()).forEach(r::addHeader);
            return r;
        };
    }

    @Test
    void remindersAreSentOnceOnProAndNeverOnEssentiel() throws Exception {
        assertThat(reminders.run(NOW)).isEqualTo(1);
        assertThat(emails.sent()).extracting(FakeEmails.Sent::recipient).containsExactly("salma@org-pro.test");
        assertThat(emails.sent().get(0).template()).isEqualTo("appointment.reminder");
        assertThat(emails.sent().get(0).param("name")).isEqualTo("Salma");
        // once only
        assertThat(reminders.run(NOW.plusSeconds(3600))).isZero();
        // a suspended organization reminds nobody
        try (Connection c = AppointmentTestDatabase.superuser(URL); Statement s = c.createStatement()) {
            s.execute("UPDATE appointment SET reminder_sent_at = NULL");
        }
        FakeStanding.STATUS.put("org-pro", "SUSPENDED");
        emails.clear();
        assertThat(reminders.run(NOW)).isZero();
        assertThat(emails.sent()).isEmpty();
        try (Connection c = AppointmentTestDatabase.superuser(URL); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT count(*) FROM appointment WHERE reminder_sent_at IS NOT NULL")) {
            rs.next();
            assertThat(rs.getLong(1)).isZero();
        }
    }

    @Test
    void theRegularExportIsProOnlyAndTheFullExportIsForEveryPlan() throws Exception {
        TenantContext essentiel = new TenantContext("a", "", "org-ess", "ACTIVE", "ORG_ADMIN", List.of("site-e"), false, List.of());
        TenantContext pro = new TenantContext("a", "", "org-pro", "ACTIVE", "ORG_ADMIN", List.of("site-p"), false, PRO);
        MvcResult locked = mvc.perform(get("/api/appointments/export").param("siteId", "site-e").with(as(essentiel))).andReturn();
        assertThat(locked.getResponse().getStatus()).isEqualTo(403);
        assertThat(locked.getResponse().getContentAsString()).contains("MODULE_LOCKED");
        String csv = mvc.perform(get("/api/appointments/export").param("siteId", "site-p").with(as(pro))).andReturn().getResponse().getContentAsString();
        assertThat(csv).startsWith("starts_at;queue_id;reason;customer;status").contains("\"Salma\"").doesNotContain("org-ess");
        String full = mvc.perform(get("/api/appointments/export/full").with(as(essentiel))).andReturn().getResponse().getContentAsString();
        assertThat(full).contains("salma@org-ess.test").doesNotContain("org-pro");
    }
}
