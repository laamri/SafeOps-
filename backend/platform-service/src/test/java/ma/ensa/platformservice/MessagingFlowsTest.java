package ma.ensa.platformservice;

import com.jayway.jsonpath.JsonPath;
import ma.ensa.platformservice.billing.BillingFixture;
import ma.ensa.platformservice.billing.Invoices;
import ma.ensa.platformservice.billing.Purge;
import ma.ensa.tiko.messaging.EventEnvelope;
import ma.ensa.tiko.messaging.EventTypes;
import ma.ensa.tiko.messaging.InMemoryMessageBus;
import ma.ensa.tiko.messaging.OutboxRelay;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Step 3.3, platform side: the four flows that moved to the broker. E-mails are stored in the
 * business transaction and delivered afterwards; the services' audit events and purge
 * confirmations land in the audit log; invoices and payments are published for accounting; a broker
 * outage never blocks a signup.
 */
class MessagingFlowsTest extends PlatformIntegrationTest {

    @Autowired
    InMemoryMessageBus bus;
    @Autowired
    OutboxRelay relay;
    @Autowired
    Purge purge;
    @Autowired
    Invoices invoices;
    @Autowired
    PlatformTransactionManager transactions;

    @BeforeEach
    void quiet() {
        bus.pump(relay);
        bus.reset();
    }

    static EventEnvelope event(String type, BillingFixture org, Map<String, Object> payload) {
        return EventEnvelope.of(type, 1, org.id.toString(), payload, Clock.systemUTC());
    }

    @Test
    void aSignupWorksWhileTheBrokerIsDownItsEmailIsDeliveredAfterwards() throws Exception {
        bus.setDown(true);
        String email = "broker.down." + System.nanoTime() + "@example.com";
        String created = mvc.perform(post("/api/platform/signup").contentType(MediaType.APPLICATION_JSON).content(SignupTest.body(email)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String org = JsonPath.read(created, "$.organizationId");
        assertThat(relay.drain()).isZero();
        assertThat(SignupTest.single("SELECT status FROM email_outbox WHERE recipient = ?", email)).isEqualTo("QUEUED");
        // the verification e-mail and the first month's invoice wait in the outbox
        assertThat(SignupTest.count("SELECT count(*) FROM event_outbox WHERE organization_id = ? AND published_at IS NULL AND type IN ('EmailQueued', 'InvoiceIssued')", org))
                .isEqualTo(2);
        bus.setDown(false);
        bus.pump(relay);
        assertThat(SignupTest.single("SELECT status FROM email_outbox WHERE recipient = ?", email)).isEqualTo("SENT");
    }

    @Test
    void aCustomerEmailRequestedTwiceIsStoredAndDeliveredOnce() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        EventEnvelope request = MessagingSupport.customerEmail(bus, relay, org.id, "client@ex.test", "appointment.reminder",
                Map.of("name", "Salma", "when", "lundi 30 novembre 2026 à 09:30", "reason", "Analyse"));
        bus.redeliver(request);
        bus.pump(relay);
        assertThat(org.count("SELECT count(*) FROM email_outbox WHERE organization_id = :org")).isEqualTo(1);
        assertThat(bus.published(EventTypes.EMAIL_QUEUED)).hasSize(1);
        assertThat(org.value("SELECT status FROM email_outbox WHERE organization_id = :org")).isEqualTo("SENT");
        // written in French from the dictionary
        assertThat(org.value("SELECT subject FROM email_outbox WHERE organization_id = :org")).isEqualTo("Rappel de votre rendez-vous");
        assertThat(org.value("SELECT body FROM email_outbox WHERE organization_id = :org")).asString()
                .startsWith("Bonjour Salma,").contains("lundi 30 novembre 2026 à 09:30 (Analyse)");
        // the e-mail queued event carries no address and no content: its id only
        assertThat(bus.published(EventTypes.EMAIL_QUEUED).get(0).payload()).containsOnlyKeys("emailId");
    }

    @Test
    void aMalformedOrForeignEmailRequestIsDroppedNotRetried() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        bus.publish(event(EventTypes.EMAIL_REQUESTED, org, Map.of("recipient", "not-an-address", "subject", "s", "body", "b")));
        // a service may only ask for a customer template (not, say, the platform's verification e-mail)
        bus.publish(new EventEnvelope(java.util.UUID.randomUUID(), EventTypes.EMAIL_REQUESTED, 2, org.id.toString(), java.time.Instant.now(),
                Map.of("recipient", "a@b.test", "template", "signup.verify", "params", Map.of("link", "https://evil.test"))));
        bus.publish(EventEnvelope.of(EventTypes.EMAIL_REQUESTED, 1, java.util.UUID.randomUUID().toString(),
                Map.of("recipient", "a@b.test", "subject", "s", "body", "b"), Clock.systemUTC()));
        bus.pump(relay);
        assertThat(org.count("SELECT count(*) FROM email_outbox WHERE organization_id = :org")).isZero();
        assertThat(bus.deadLetters()).isEmpty();
    }

    @Test
    void auditEventsOfTheServicesLandInTheOrganizationsAuditLogOnce() throws Exception {
        BillingFixture org = BillingFixture.create("MULTI_SITES", "ACTIVE", null, "2026-12-01");
        EventEnvelope transfer = event(EventTypes.AUDIT_RECORDED, org, Map.of("actor", "agent@org.test", "code", "TICKET_TRANSFERRED", "detail", "A-004: Accueil -> Analyses"));
        bus.publish(transfer);
        bus.publish(event(EventTypes.AUDIT_RECORDED, org, Map.of("actor", "x", "code", "drop table", "detail", "")));
        bus.pump(relay);
        bus.redeliver(transfer);
        bus.pump(relay);
        assertThat(org.count("SELECT count(*) FROM audit_log WHERE organization_id = :org AND code = 'TICKET_TRANSFERRED'")).isEqualTo(1);
        assertThat(org.value("SELECT actor FROM audit_log WHERE organization_id = :org AND code = 'TICKET_TRANSFERRED'")).isEqualTo("agent@org.test");
        assertThat(org.count("SELECT count(*) FROM audit_log WHERE organization_id = :org AND code NOT IN ('TICKET_TRANSFERRED')")).isZero();
    }

    @Test
    void thePurgeAsksTheServicesThroughTheBrokerAndRecordsTheirConfirmations() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "CANCELLED", null, "2026-12-01");
        new TransactionTemplate(transactions).executeWithoutResult(s -> purge.organization(org.id));
        bus.pump(relay);
        assertThat(bus.published(EventTypes.ORGANIZATION_PURGE_REQUESTED)).singleElement()
                .satisfies(e -> assertThat(e.organizationId()).isEqualTo(org.id.toString()));
        bus.publish(event(EventTypes.ORGANIZATION_PURGED, org, Map.of("service", "queue-service", "deleted", Map.of("tickets", 12, "queues", 2))));
        bus.pump(relay);
        assertThat(org.value("SELECT detail FROM audit_log WHERE organization_id = :org AND code = 'SERVICE_DATA_PURGED'"))
                .isEqualTo("queue-service: queues 2, tickets 12");
    }

    @Test
    void aDeliveryFailureIsRetriedThenMarkedFailedTheCauseStands() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        PlatformTestConfiguration.TRANSPORT_FAILS.set(true);
        try {
            MessagingSupport.customerEmail(bus, relay, org.id, "client@ex.test", "queue.soon_ahead",
                    Map.of("code", "A-007", "queue", "Accueil", "counter", "Poste 1", "ahead", "2"));
        } finally {
            PlatformTestConfiguration.TRANSPORT_FAILS.set(false);
        }
        assertThat(org.value("SELECT status FROM email_outbox WHERE organization_id = :org")).isEqualTo("FAILED");
        assertThat(org.count("SELECT attempts FROM email_outbox WHERE organization_id = :org")).isEqualTo(5);
        assertThat(org.value("SELECT last_error FROM email_outbox WHERE organization_id = :org")).isEqualTo("simulated SMTP failure");
        assertThat(bus.deadLetters()).singleElement().satisfies(d -> {
            assertThat(d.queue()).isEqualTo("platform.email");
            assertThat(d.attempts()).isEqualTo(5);
        });
    }

    @Test
    void anIssuedInvoiceIsPublishedForAccountingWithNoPersonalData() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        new TransactionTemplate(transactions).executeWithoutResult(s -> invoices.monthly(org.id, "PRO", LocalDate.parse("2026-12-01")));
        bus.pump(relay);
        assertThat(bus.published(EventTypes.INVOICE_ISSUED)).singleElement().satisfies(e -> {
            assertThat(e.organizationId()).isEqualTo(org.id.toString());
            assertThat(e.version()).isEqualTo(1);
            assertThat(e.payload()).containsKeys("invoiceId", "number", "kind", "plan", "periodStart", "periodEnd", "amountMinor", "currency", "dueDate");
            assertThat(e.payload().toString()).doesNotContain("@");
        });
    }
}
