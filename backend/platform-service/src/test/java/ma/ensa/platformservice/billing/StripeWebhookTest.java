package ma.ensa.platformservice.billing;

import ma.ensa.platformservice.PlatformIntegrationTest;
import ma.ensa.platformservice.PlatformTestConfiguration;
import ma.ensa.platformservice.PostgresSupport;
import ma.ensa.platformservice.SignupTest;
import ma.ensa.platformservice.billing.provider.SignedEvents;
import ma.ensa.tiko.messaging.InMemoryMessageBus;
import ma.ensa.tiko.messaging.OutboxRelay;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Step 3.5: Stripe TEST mode, end to end through POST /api/platform/webhooks/stripe, with events
 * shaped like Stripe's (checkout.session.completed, with the payer's details Stripe includes) and
 * signed with Stripe's scheme. Duplicates and out-of-order events change nothing; no card or payer
 * data is stored anywhere. (The real Stripe service is exercised with the Stripe CLI, see
 * docs/STRIPE_TEST.md: it needs the test keys, which are not in the repository.)
 */
@org.springframework.context.annotation.Import(StripeWebhookTest.StripeMode.class)
class StripeWebhookTest extends PlatformIntegrationTest {

    static final String WEBHOOK_SECRET = "whsec_test_" + "0123456789abcdefghijklmnopqrstuv";

    /** Stripe in TEST mode, as the platform builds it when its keys are set (the base class configures the fake one). */
    @org.springframework.boot.test.context.TestConfiguration
    static class StripeMode {
        @org.springframework.context.annotation.Bean
        @org.springframework.context.annotation.Primary
        ma.ensa.platformservice.billing.provider.PaymentProvider stripeProvider() {
            return new ma.ensa.platformservice.billing.provider.StripePaymentProvider("sk_test_" + "dummyKeyForTheTestsOnly0123456789", WEBHOOK_SECRET,
                    org.springframework.web.client.RestClient.builder(), "http://127.0.0.1:9", PlatformTestConfiguration.CLOCK);
        }
    }

    @Autowired
    InMemoryMessageBus bus;
    @Autowired
    OutboxRelay relay;

    record Pending(BillingFixture org, UUID payment, String session) {
    }

    /** A late organization with an open invoice, and the Stripe Checkout Session it is paying. */
    Pending pending() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "PAST_DUE", null, "2026-11-20");
        UUID invoice = org.openInvoice("MONTHLY", "2026-11-20", "2026-12-19", "2026-11-20");
        UUID payment = UUID.randomUUID();
        String session = "cs_test_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection c = PostgresSupport.superuser(); Statement s = c.createStatement()) {
            s.execute(("INSERT INTO payment (id, organization_id, provider, provider_ref, amount_minor, currency, status, created_at)"
                    + " VALUES ('%s', '%s', 'STRIPE', '%s', 49900, 'MAD', 'PENDING', now())").formatted(payment, org.id, session));
            s.execute("INSERT INTO payment_invoice (payment_id, invoice_id, organization_id) VALUES ('%s', '%s', '%s')".formatted(payment, invoice, org.id));
        }
        return new Pending(org, payment, session);
    }

    /** What Stripe sends: the whole session, payer details included (which the platform must not keep). */
    static byte[] completed(String eventId, Instant created, Pending p) {
        return ("""
                {"id":"%s","object":"event","api_version":"2025-01-27.acacia","type":"checkout.session.completed","created":%d,"livemode":false,
                 "data":{"object":{"id":"%s","object":"checkout.session","mode":"payment","payment_status":"paid","status":"complete",
                  "amount_total":49900,"currency":"mad","metadata":{"payment_id":"%s","organization_id":"%s"},
                  "customer_details":{"email":"payer.secret@example.test","name":"Card Holder Secret","address":{"country":"MA"}},
                  "payment_method_types":["card"],"payment_intent":"pi_test_123"}}}"""
                .formatted(eventId, created.getEpochSecond(), p.session(), p.payment(), p.org().id)).getBytes(StandardCharsets.UTF_8);
    }

    ResultActions send(byte[] body) throws Exception {
        return mvc.perform(post("/api/platform/webhooks/stripe").contentType(MediaType.APPLICATION_JSON).content(body)
                .header(SignedEvents.HEADER, SignedEvents.sign(body, WEBHOOK_SECRET, PlatformTestConfiguration.CLOCK.instant())));
    }

    @Test
    void aStripeCheckoutCompletedIsAppliedOnceDuplicatesAndOutOfOrderEventsChangeNothing() throws Exception {
        Pending p = pending();
        Instant now = PlatformTestConfiguration.CLOCK.instant();
        byte[] event = completed("evt_" + UUID.randomUUID().toString().replace("-", ""), now, p);
        send(event).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("APPLIED"));
        assertThat(p.org().status()).isEqualTo("ACTIVE");
        assertThat(SignupTest.single("SELECT status FROM payment WHERE id = ?", p.payment())).isEqualTo("SUCCEEDED");

        // Stripe retries a delivery: the same event, again
        send(event).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("DUPLICATE"));
        // an older event arrives after the newer one (Stripe does not guarantee the order)
        byte[] older = completed("evt_" + UUID.randomUUID().toString().replace("-", ""), now.minusSeconds(120), p);
        send(older).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("IGNORED_STALE"));
        assertThat(p.org().count("SELECT count(*) FROM audit_log WHERE organization_id = :org AND code = 'PAYMENT_RECEIVED'")).isEqualTo(1);
        bus.pump(relay);
        assertThat(bus.published("PaymentRecorded").stream().filter(e -> e.organizationId().equals(p.org().id.toString()))).hasSize(1);

        // a forged event (wrong secret) is refused before anything is read
        byte[] forged = completed("evt_forged", now, p);
        mvc.perform(post("/api/platform/webhooks/stripe").contentType(MediaType.APPLICATION_JSON).content(forged)
                        .header(SignedEvents.HEADER, SignedEvents.sign(forged, "whsec_wrong", now)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void noCardOrPayerDataIsStoredAnywhere() throws Exception {
        Pending p = pending();
        send(completed("evt_" + UUID.randomUUID().toString().replace("-", ""), PlatformTestConfiguration.CLOCK.instant(), p))
                .andExpect(jsonPath("$.outcome").value("APPLIED"));
        bus.pump(relay);
        // every table of the platform, as text
        StringBuilder all = new StringBuilder();
        try (Connection c = PostgresSupport.superuser(); Statement s = c.createStatement();
             ResultSet tables = s.executeQuery("SELECT tablename FROM pg_tables WHERE schemaname = 'public'")) {
            List<String> names = new java.util.ArrayList<>();
            while (tables.next()) {
                names.add(tables.getString(1));
            }
            for (String table : names) {
                try (Statement t = c.createStatement(); ResultSet rows = t.executeQuery("SELECT row_to_json(x)::text FROM \"" + table + "\" x")) {
                    while (rows.next()) {
                        all.append(rows.getString(1)).append('\n');
                    }
                }
            }
        }
        assertThat(all).doesNotContain("payer.secret@example.test").doesNotContain("Card Holder Secret").doesNotContain("pi_test_123");
        // only the session reference is kept, as the payment's provider reference
        assertThat(all).contains(p.session());
        assertThat(bus.published()).allSatisfy(e -> assertThat(e.payload().toString()).doesNotContain("payer.secret").doesNotContain("Card Holder"));
    }
}
