package ma.ensa.platformservice;

import com.jayway.jsonpath.JsonPath;
import ma.ensa.platformservice.billing.BillingFixture;
import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Clock;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Step 2C.4, platform side: the plan's modules for jobs, customer e-mails through the outbox, the full export. */
class PlatformModulesTest extends PlatformIntegrationTest {

    final ContextSigner signer = new ContextSigner(KEY, Clock.systemUTC(), Duration.ofSeconds(30));

    RequestPostProcessor as(TenantContext caller) {
        return r -> {
            signer.sign(caller, r.getMethod(), r.getRequestURI()).forEach(r::addHeader);
            return r;
        };
    }

    @Test
    void theStandingCarriesThePlansModulesFullStatsBeingProAndMultiSites() throws Exception {
        BillingFixture essentiel = BillingFixture.create("ESSENTIEL", "ACTIVE", null, "2026-12-01");
        BillingFixture pro = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        TenantContext service = TenantContext.service("appointment-service");
        String e = mvc.perform(get("/internal/organizations/" + essentiel.id + "/standing").param("site", essentiel.siteCenter.toString()).with(as(service)))
                .andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<List<String>>read(e, "$.modules")).isEmpty();
        String p = mvc.perform(get("/internal/organizations/" + pro.id + "/standing").param("site", pro.siteCenter.toString()).with(as(service)))
                .andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<List<String>>read(p, "$.modules")).contains("REMINDERS", "EXPORT", "FULL_STATS").doesNotContain("AUDIT");
        assertThat(SignupTest.single("SELECT 'FULL_STATS' = ANY (modules) FROM plan WHERE code = 'MULTI_SITES'")).isEqualTo(true);
        assertThat(SignupTest.single("SELECT 'FULL_STATS' = ANY (modules) FROM plan WHERE code = 'ESSENTIEL'")).isEqualTo(false);
    }

    @org.springframework.beans.factory.annotation.Autowired
    ma.ensa.tiko.messaging.InMemoryMessageBus bus;
    @org.springframework.beans.factory.annotation.Autowired
    ma.ensa.tiko.messaging.OutboxRelay relay;

    /** Phase 3: customer e-mails of the services arrive as events (no HTTP endpoint any more). */
    @Test
    void customerEmailsOfTheServicesArriveAsEventsAndAreDelivered() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        MessagingSupport.customerEmail(bus, relay, org.id, "client@ex.test", "queue.soon_next",
                java.util.Map.of("code", "A-003", "queue", "Accueil", "counter", "Poste 1"));
        assertThat(org.value("SELECT subject FROM email_outbox WHERE organization_id = :org")).isEqualTo("Bientôt votre tour - A-003");
        assertThat(org.count("SELECT count(*) FROM email_outbox WHERE organization_id = :org AND recipient = 'client@ex.test' AND status = 'SENT'")).isEqualTo(1);
        // the old HTTP path is gone
        TenantContext service = TenantContext.service("queue-service");
        mvc.perform(post("/internal/organizations/" + org.id + "/emails").with(as(service)).contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(status().isNotFound());
    }

    @Test
    void theFullExportIsForEveryPlanAndTheOrgAdminOnly() throws Exception {
        BillingFixture org = BillingFixture.create("ESSENTIEL", "ACTIVE", null, "2026-12-01");
        org.openInvoice("MONTHLY", "2026-12-01", "2026-12-31", "2026-12-01");
        TenantContext admin = new TenantContext(org.youSubject, "", org.id.toString(), "ACTIVE", "ORG_ADMIN", List.of(), false);
        String full = mvc.perform(get("/api/platform/export/full").with(as(admin))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<List<Object>>read(full, "$.sites")).hasSize(2);
        assertThat(JsonPath.<List<Object>>read(full, "$.team")).hasSize(4);
        assertThat(JsonPath.<List<Object>>read(full, "$.invoices")).hasSize(1);
        // also while suspended: an organization can always take its data
        TenantContext suspended = new TenantContext(org.youSubject, "", org.id.toString(), "SUSPENDED", "ORG_ADMIN", List.of(), false);
        mvc.perform(get("/api/platform/export/full").with(as(suspended))).andExpect(status().isOk());
        TenantContext agent = new TenantContext("subject-" + org.agent, "", org.id.toString(), "ACTIVE", "AGENT", List.of(org.siteCenter.toString()), false);
        mvc.perform(get("/api/platform/export/full").with(as(agent))).andExpect(status().isForbidden());
    }
}
