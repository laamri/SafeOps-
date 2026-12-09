package ma.ensa.platformservice.billing;

import ma.ensa.platformservice.billing.provider.FakePaymentProvider;
import ma.ensa.platformservice.billing.provider.PaymentProvider.CheckoutRequest;
import ma.ensa.platformservice.billing.provider.PaymentProvider.InvalidSignatureException;
import ma.ensa.platformservice.billing.provider.PaymentProvider.ProviderEvent;
import ma.ensa.platformservice.billing.provider.PaymentProvider.ProviderUnavailableException;
import ma.ensa.platformservice.billing.provider.SignedEvents;
import ma.ensa.platformservice.billing.provider.StripePaymentProvider;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** Step 2B.2: the two payment providers and the signature scheme they share. */
class PaymentProviderTest {

    static final Instant NOW = Instant.parse("2026-11-21T10:00:00Z");
    static final Clock CLOCK = Clock.fixed(NOW, ZoneId.of("Africa/Casablanca"));
    static final String SECRET = "whsec_test_secret_for_unit_tests_0123456789";
    static final String KEY = "sk_test_unit_key_0123456789abcdef";

    static CheckoutRequest request(Integer amount) {
        return new CheckoutRequest(UUID.fromString("00000000-0000-4000-8000-000000000001"), UUID.fromString("00000000-0000-4000-8000-000000000002"),
                "Tiko PRO, décembre 2026", amount, "MAD", "http://app.test/billing/return", "http://app.test/app/plan");
    }

    // ---------------------------------------------------------------- signature

    @Test
    void aSignedEventIsReadBack() {
        UUID payment = UUID.randomUUID();
        byte[] body = SignedEvents.checkoutCompleted("evt_1", NOW, "cs_1", payment, true);
        ProviderEvent event = SignedEvents.verify(body, SignedEvents.sign(body, SECRET, NOW), SECRET, CLOCK);
        assertThat(event.id()).isEqualTo("evt_1");
        assertThat(event.isCheckoutCompleted()).isTrue();
        assertThat(event.paid()).isTrue();
        assertThat(event.paymentId()).isEqualTo(payment);
        assertThat(event.createdAt()).isEqualTo(NOW);
    }

    @Test
    void aBadSignatureATamperedBodyOrAnOldSignatureIsRefused() {
        byte[] body = SignedEvents.checkoutCompleted("evt_2", NOW, "cs_2", UUID.randomUUID(), true);
        String good = SignedEvents.sign(body, SECRET, NOW);
        assertThatThrownBy(() -> SignedEvents.verify(body, SignedEvents.sign(body, "whsec_another_secret_000000000000", NOW), SECRET, CLOCK))
                .isInstanceOf(InvalidSignatureException.class);
        byte[] tampered = new String(body, StandardCharsets.UTF_8).replace("\"paid\"", "\"PAID\"").getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> SignedEvents.verify(tampered, good, SECRET, CLOCK)).isInstanceOf(InvalidSignatureException.class);
        // replay of a captured event: its signature is too old
        String old = SignedEvents.sign(body, SECRET, NOW.minus(Duration.ofMinutes(6)));
        assertThatThrownBy(() -> SignedEvents.verify(body, old, SECRET, CLOCK)).isInstanceOf(InvalidSignatureException.class);
        for (String header : new String[]{null, "", "v1=abc", "t=abc,v1=abc", "t=" + NOW.getEpochSecond()}) {
            assertThatThrownBy(() -> SignedEvents.verify(body, header, SECRET, CLOCK)).as(String.valueOf(header)).isInstanceOf(InvalidSignatureException.class);
        }
        // a header carrying several signatures is accepted when one matches (Stripe rotates secrets that way)
        String two = good.replace(",v1=", ",v1=0000,v1=");
        assertThat(SignedEvents.verify(body, two, SECRET, CLOCK).id()).isEqualTo("evt_2");
    }

    // ---------------------------------------------------------------- Stripe

    @Test
    void stripeAcceptsTestModeKeysOnly() {
        for (String live : new String[]{"sk_live_abcdef", "rk_live_abcdef", "", null}) {
            Throwable refused = catchThrowable(() -> new StripePaymentProvider(live, SECRET, RestClient.builder(), "https://api.stripe.com", CLOCK));
            assertThat(refused).as(String.valueOf(live)).isInstanceOf(IllegalStateException.class);
            if (live != null && !live.isEmpty()) {
                assertThat(refused.getMessage()).doesNotContain(live);
            }
        }
        assertThatThrownBy(() -> new StripePaymentProvider(KEY, "not-a-whsec", RestClient.builder(), "https://api.stripe.com", CLOCK))
                .isInstanceOf(IllegalStateException.class);
        StripePaymentProvider stripe = new StripePaymentProvider(KEY, SECRET, RestClient.builder(), "https://api.stripe.com", CLOCK);
        assertThat(stripe.toString()).doesNotContain(KEY).doesNotContain(SECRET);
    }

    @Test
    void stripeOpensACheckoutSessionWithTheAmountAndThePaymentId() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.stripe.com/v1/checkout/sessions"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer " + KEY))
                .andExpect(header("Idempotency-Key", "tiko-payment-00000000-0000-4000-8000-000000000001"))
                .andExpect(content().formDataContains(java.util.Map.of(
                        "mode", "payment",
                        "metadata[payment_id]", "00000000-0000-4000-8000-000000000001",
                        "line_items[0][price_data][currency]", "mad",
                        "line_items[0][price_data][unit_amount]", "16633")))
                .andRespond(withSuccess("{\"id\":\"cs_test_123\",\"url\":\"https://checkout.stripe.com/c/pay/cs_test_123\"}", MediaType.APPLICATION_JSON));
        StripePaymentProvider stripe = new StripePaymentProvider(KEY, SECRET, builder, "https://api.stripe.com", CLOCK);
        var checkout = stripe.startCheckout(request(16633));
        assertThat(checkout.providerRef()).isEqualTo("cs_test_123");
        assertThat(checkout.redirectUrl()).startsWith("https://checkout.stripe.com/");
        server.verify();
    }

    @Test
    void stripeRefusesAnUndecidedPriceAndHidesItsErrors() {
        StripePaymentProvider stripe = new StripePaymentProvider(KEY, SECRET, RestClient.builder(), "https://api.stripe.com", CLOCK);
        assertThatThrownBy(() -> stripe.startCheckout(request(null))).isInstanceOf(StripePaymentProvider.PriceNotSetException.class);

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.stripe.com/v1/checkout/sessions"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).body("{\"error\":{\"message\":\"Invalid API Key provided: " + KEY + "\"}}"));
        StripePaymentProvider failing = new StripePaymentProvider(KEY, SECRET, builder, "https://api.stripe.com", CLOCK);
        Throwable error = catchThrowable(() -> failing.startCheckout(request(100)));
        assertThat(error).isInstanceOf(ProviderUnavailableException.class);
        assertThat(error.getMessage()).contains("401").doesNotContain(KEY);
    }

    // ---------------------------------------------------------------- fake

    @Test
    void theFakeProviderSignsItsOwnEventsAndNothingElse() {
        FakePaymentProvider fake = new FakePaymentProvider(SECRET, "http://app.test", CLOCK);
        var checkout = fake.startCheckout(request(null));
        assertThat(checkout.providerRef()).startsWith("fake_cs_").hasSizeGreaterThan(40);
        assertThat(checkout.redirectUrl()).isEqualTo("http://app.test/billing/checkout/fake?session=" + checkout.providerRef()
                + "&next=http%3A%2F%2Fapp.test%2Fbilling%2Freturn&back=http%3A%2F%2Fapp.test%2Fapp%2Fplan");

        UUID payment = UUID.randomUUID();
        var event = fake.completedEvent(checkout.providerRef(), payment);
        ProviderEvent read = fake.verify(event.body(), event.signature());
        assertThat(read.paid()).isTrue();
        assertThat(read.paymentId()).isEqualTo(payment);
        assertThat(read.providerRef()).isEqualTo(checkout.providerRef());

        FakePaymentProvider other = new FakePaymentProvider("another-fake-secret-0123456789abcdef", "http://app.test", CLOCK);
        assertThatThrownBy(() -> other.verify(event.body(), event.signature())).isInstanceOf(InvalidSignatureException.class);
    }
}
