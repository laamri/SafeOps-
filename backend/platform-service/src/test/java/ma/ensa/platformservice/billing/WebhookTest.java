package ma.ensa.platformservice.billing;

import com.jayway.jsonpath.JsonPath;
import ma.ensa.platformservice.PlatformIntegrationTest;
import ma.ensa.platformservice.PlatformTestConfiguration;
import ma.ensa.platformservice.PostgresSupport;
import ma.ensa.platformservice.SignupTest;
import ma.ensa.platformservice.billing.provider.SignedEvents;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Step 2B.3: the provider's signed events, on the raw body. */
class WebhookTest extends PlatformIntegrationTest {

    static final Instant NOW = PlatformTestConfiguration.NOW;

    record Pending(UUID organizationId, UUID paymentId, String session) {
    }

    /** A signup with a verified e-mail and an open checkout for its first month. */
    Pending pending(String email) throws Exception {
        String created = mvc.perform(post("/api/platform/signup").contentType(MediaType.APPLICATION_JSON).content(SignupTest.body(email)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID organizationId = UUID.fromString(JsonPath.read(created, "$.organizationId"));
        try (Connection c = PostgresSupport.superuser(); Statement s = c.createStatement()) {
            s.execute("UPDATE membership SET email_verified = true WHERE organization_id = '" + organizationId + "'");
        }
        return checkout(organizationId, created);
    }

    Pending checkout(UUID organizationId, String created) throws Exception {
        String redirect = JsonPath.read(mvc.perform(post("/api/platform/signup/" + JsonPath.read(created, "$.signupId") + "/checkout")
                .header("X-Signup-Token", (String) JsonPath.read(created, "$.signupToken"))).andReturn().getResponse().getContentAsString(), "$.redirectUrl");
        String session = redirect.replaceAll(".*[?&]session=([^&]+).*", "$1");
        UUID payment = UUID.fromString(String.valueOf(SignupTest.single("SELECT id::text FROM payment WHERE provider_ref = ?", session)));
        return new Pending(organizationId, payment, session);
    }

    ResultActions send(byte[] body, String signature) throws Exception {
        var request = post("/api/platform/webhooks/fake").contentType(MediaType.APPLICATION_JSON).content(body);
        return mvc.perform(signature == null ? request : request.header(SignedEvents.HEADER, signature));
    }

    static byte[] paid(String eventId, Instant created, Pending p) {
        return SignedEvents.checkoutCompleted(eventId, created, p.session(), p.paymentId(), true);
    }

    static String sign(byte[] body) {
        return SignedEvents.sign(body, FAKE_SECRET, NOW);
    }

    static String statusOf(UUID organizationId) throws Exception {
        return String.valueOf(SignupTest.single("SELECT status FROM organization WHERE id = ?", organizationId));
    }

    static long events(String eventId) throws Exception {
        return SignupTest.count("SELECT count(*) FROM webhook_event WHERE event_id = ?", eventId);
    }

    @Test
    void aValidSignedEventActivatesTheOrganization() throws Exception {
        Pending p = pending("hook.valid@example.com");
        byte[] body = paid("evt_valid_" + UUID.randomUUID(), NOW, p);
        send(body, sign(body)).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("APPLIED"));
        assertThat(statusOf(p.organizationId())).isEqualTo("ACTIVE");
        assertThat(SignupTest.single("SELECT status FROM payment WHERE id = ?", p.paymentId())).isEqualTo("SUCCEEDED");
    }

    @org.springframework.beans.factory.annotation.Autowired
    ma.ensa.tiko.messaging.InMemoryMessageBus bus;
    @org.springframework.beans.factory.annotation.Autowired
    ma.ensa.tiko.messaging.OutboxRelay relay;

    /** Phase 3: the webhook never waits for the broker; its events wait in the outbox and flow afterwards. */
    @Test
    void aWebhookWorksWhileTheBrokerIsDownItsEventsFlowAfterwards() throws Exception {
        bus.pump(relay);
        bus.reset();
        bus.setDown(true);
        Pending p = pending("hook.brokerdown@example.com");
        byte[] body = paid("evt_down_" + UUID.randomUUID(), NOW, p);
        send(body, sign(body)).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("APPLIED"));
        assertThat(statusOf(p.organizationId())).isEqualTo("ACTIVE");
        assertThat(relay.drain()).isZero();
        assertThat(SignupTest.count("SELECT count(*) FROM event_outbox WHERE organization_id = ? AND type = 'PaymentRecorded' AND published_at IS NULL",
                p.organizationId().toString())).isEqualTo(1);
        bus.setDown(false);
        bus.pump(relay);
        assertThat(bus.published("PaymentRecorded")).anySatisfy(e -> {
            assertThat(e.organizationId()).isEqualTo(p.organizationId().toString());
            assertThat(e.payload()).containsKeys("paymentId", "amountMinor", "currency", "invoices").doesNotContainKey("email");
        });
        // the same signed event again: nothing new, not even an event
        long recorded = bus.published("PaymentRecorded").size();
        send(body, sign(body)).andExpect(status().isOk());
        bus.pump(relay);
        assertThat(bus.published("PaymentRecorded")).hasSize((int) recorded);
    }

    @Test
    void aBadOrMissingSignatureIsRejectedAndChangesNothing() throws Exception {
        Pending p = pending("hook.badsig@example.com");
        String id = "evt_bad_" + UUID.randomUUID();
        byte[] body = paid(id, NOW, p);
        send(body, SignedEvents.sign(body, "another-secret-not-the-provider-0123456789", NOW))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_SIGNATURE"));
        send(body, null).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_SIGNATURE"));
        // a correct signature over another body
        byte[] other = paid("evt_other", NOW, p);
        send(body, sign(other)).andExpect(status().isBadRequest());
        // the body changed after signing (one character)
        byte[] tampered = new String(body, StandardCharsets.UTF_8).replace("\"paid\"", "\"Paid\"").getBytes(StandardCharsets.UTF_8);
        send(tampered, sign(body)).andExpect(status().isBadRequest());
        assertThat(events(id)).isZero();
        assertThat(statusOf(p.organizationId())).isEqualTo("PENDING_PAYMENT");
    }

    @Test
    void aDuplicateEventIsIgnored() throws Exception {
        Pending p = pending("hook.duplicate@example.com");
        String id = "evt_dup_" + UUID.randomUUID();
        byte[] body = paid(id, NOW, p);
        send(body, sign(body)).andExpect(jsonPath("$.outcome").value("APPLIED"));
        send(body, sign(body)).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("DUPLICATE"));
        assertThat(events(id)).isEqualTo(1);
        assertThat(SignupTest.count("SELECT count(*) FROM audit_log WHERE organization_id = ? AND code = 'PAYMENT_RECEIVED'", p.organizationId())).isEqualTo(1);
    }

    @Test
    void aReplayedEventIsRejected() throws Exception {
        Pending p = pending("hook.replay@example.com");
        byte[] body = paid("evt_replay_" + UUID.randomUUID(), NOW, p);
        // captured and sent again later: its signature is older than the tolerance
        String old = SignedEvents.sign(body, FAKE_SECRET, NOW.minus(Duration.ofMinutes(10)));
        send(body, old).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_SIGNATURE"));
        assertThat(statusOf(p.organizationId())).isEqualTo("PENDING_PAYMENT");
    }

    @Test
    void anOutOfOrderEventIsIgnored() throws Exception {
        Pending p = pending("hook.order@example.com");
        // a second checkout for the same invoice (the customer opened the payment page twice)
        String created = "{\"signupId\":\"" + SignupTest.single("SELECT id::text FROM signup_session WHERE organization_id = ?", p.organizationId()) + "\"}";
        UUID second = UUID.randomUUID();
        try (Connection c = PostgresSupport.superuser(); Statement s = c.createStatement()) {
            s.execute("INSERT INTO payment (id, organization_id, provider, provider_ref, status, created_at) VALUES ('" + second + "', '" + p.organizationId() + "', 'FAKE', 'fake_cs_second_" + second + "', 'PENDING', now())");
        }
        Pending later = new Pending(p.organizationId(), second, "fake_cs_second_" + second);
        byte[] newer = paid("evt_new_" + UUID.randomUUID(), NOW, later);
        send(newer, sign(newer)).andExpect(jsonPath("$.outcome").value("APPLIED"));
        // the older event arrives after the newer one
        String olderId = "evt_old_" + UUID.randomUUID();
        byte[] older = paid(olderId, NOW.minusSeconds(60), p);
        send(older, sign(older)).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("IGNORED_STALE"));
        assertThat(SignupTest.single("SELECT outcome FROM webhook_event WHERE event_id = ?", olderId)).isEqualTo("IGNORED_STALE");
        assertThat(SignupTest.single("SELECT status FROM payment WHERE id = ?", p.paymentId())).isEqualTo("PENDING");
        assertThat(SignupTest.count("SELECT count(*) FROM audit_log WHERE organization_id = ? AND code = 'PAYMENT_TO_REVIEW'", p.organizationId())).isEqualTo(1);
        assertThat(created).isNotBlank();
    }

    /** Step 2C.0: a stale event may be a real payment: it becomes a visible item to review, audited. */
    @Test
    void aStaleEventBecomesAPaymentToReviewForTheProvider() throws Exception {
        Pending p = pending("hook.review@example.com");
        UUID second = UUID.randomUUID();
        try (Connection c = PostgresSupport.superuser(); Statement s = c.createStatement()) {
            s.execute("INSERT INTO payment (id, organization_id, provider, provider_ref, status, created_at) VALUES ('" + second + "', '" + p.organizationId() + "', 'FAKE', 'fake_cs_review_" + second + "', 'PENDING', now())");
        }
        byte[] newer = paid("evt_review_new_" + UUID.randomUUID(), NOW, new Pending(p.organizationId(), second, "fake_cs_review_" + second));
        send(newer, sign(newer)).andExpect(jsonPath("$.outcome").value("APPLIED"));
        String staleId = "evt_review_old_" + UUID.randomUUID();
        byte[] older = paid(staleId, NOW.minusSeconds(120), p);
        send(older, sign(older)).andExpect(jsonPath("$.outcome").value("IGNORED_STALE"));

        ma.ensa.tiko.context.ContextSigner signer = new ma.ensa.tiko.context.ContextSigner(KEY, java.time.Clock.systemUTC(), java.time.Duration.ofSeconds(30));
        ma.ensa.tiko.context.TenantContext boss = new ma.ensa.tiko.context.TenantContext("boss", "boss@provider.test", "", "", "SUPER_ADMIN", java.util.List.of(), false);
        org.springframework.test.web.servlet.request.RequestPostProcessor asBoss = r -> {
            signer.sign(boss, r.getMethod(), r.getRequestURI()).forEach(r::addHeader);
            return r;
        };
        String list = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/platform/admin/payments-to-review").with(asBoss))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(list).contains(staleId).contains(p.paymentId().toString()).contains(p.organizationId().toString()).contains("\"paymentStatus\":\"PENDING\"");
        assertThat(SignupTest.count("SELECT count(*) FROM audit_log WHERE organization_id = ? AND code = 'PAYMENT_TO_REVIEW' AND detail LIKE ?", p.organizationId(), "%" + staleId)).isEqualTo(1);

        String after = mvc.perform(post("/api/platform/admin/payments-to-review/" + staleId + "/resolve").with(asBoss))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(after).doesNotContain(staleId);
        assertThat(SignupTest.count("SELECT count(*) FROM audit_log WHERE organization_id = ? AND code = 'PAYMENT_REVIEWED'", p.organizationId())).isEqualTo(1);
        mvc.perform(post("/api/platform/admin/payments-to-review/" + staleId + "/resolve").with(asBoss)).andExpect(status().isNotFound());
    }

    @Test
    void unknownEventsAndUnknownPaymentsAreRecordedAndIgnored() throws Exception {
        Pending p = pending("hook.unknown@example.com");
        String typeId = "evt_type_" + UUID.randomUUID();
        byte[] unknownType = new String(paid(typeId, NOW, p), StandardCharsets.UTF_8)
                .replace("checkout.session.completed", "customer.subscription.updated").getBytes(StandardCharsets.UTF_8);
        send(unknownType, sign(unknownType)).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("IGNORED_UNKNOWN_TYPE"));
        assertThat(SignupTest.single("SELECT outcome FROM webhook_event WHERE event_id = ?", typeId)).isEqualTo("IGNORED_UNKNOWN_TYPE");

        byte[] stranger = SignedEvents.checkoutCompleted("evt_stranger_" + UUID.randomUUID(), NOW, p.session(), UUID.randomUUID(), true);
        send(stranger, sign(stranger)).andExpect(jsonPath("$.outcome").value("IGNORED_UNKNOWN_PAYMENT"));

        byte[] unpaid = SignedEvents.checkoutCompleted("evt_unpaid_" + UUID.randomUUID(), NOW, p.session(), p.paymentId(), false);
        send(unpaid, sign(unpaid)).andExpect(jsonPath("$.outcome").value("IGNORED_NOT_PAID"));
        assertThat(statusOf(p.organizationId())).isEqualTo("PENDING_PAYMENT");
    }

    @Test
    void onlyTheActiveProvidersRouteExistsAndTheFakePageNeedsItsSession() throws Exception {
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        mvc.perform(post("/api/platform/webhooks/stripe").contentType(MediaType.APPLICATION_JSON).content(body)
                .header(SignedEvents.HEADER, sign(body))).andExpect(status().isNotFound());
        mvc.perform(post("/api/platform/payments/fake/complete").contentType(MediaType.APPLICATION_JSON).content("{\"session\":\"fake_cs_made_up\"}"))
                .andExpect(status().isNotFound());
    }
}
