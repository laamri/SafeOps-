package ma.ensa.platformservice.billing.provider;

import ma.ensa.platformservice.signup.Tokens;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.UUID;

/**
 * The default provider: no money moves. Its "hosted checkout" is a page of the web app that
 * says SIMULATED; when the customer confirms there, this provider produces the event Stripe would
 * send, signed with its own webhook secret, and the platform processes it through the SAME
 * webhook path (signature check included). So the fake and the real provider differ only in who
 * signs the event.
 */
public class FakePaymentProvider implements PaymentProvider {

    public static final String CODE = "FAKE";

    private final String webhookSecret;
    private final String publicUrl;
    private final Clock clock;

    public FakePaymentProvider(String webhookSecret, String publicUrl, Clock clock) {
        if (webhookSecret == null || webhookSecret.length() < 32) {
            throw new IllegalArgumentException("the fake provider needs a webhook secret of 32+ characters");
        }
        this.webhookSecret = webhookSecret;
        this.publicUrl = publicUrl;
        this.clock = clock;
    }

    @Override
    public String code() {
        return CODE;
    }

    /** The session reference is an unguessable secret: holding it is what allows to "pay" it. */
    @Override
    public Checkout startCheckout(CheckoutRequest request) {
        String ref = "fake_cs_" + Tokens.newToken();
        // like Stripe's page, the fake one sends the browser back to where the platform asked
        return new Checkout(ref, publicUrl + "/billing/checkout/fake?session=" + ref
                + "&next=" + URLEncoder.encode(request.successUrl(), StandardCharsets.UTF_8)
                + "&back=" + URLEncoder.encode(request.cancelUrl(), StandardCharsets.UTF_8));
    }

    @Override
    public ProviderEvent verify(byte[] rawBody, String signatureHeader) {
        return SignedEvents.verify(rawBody, signatureHeader, webhookSecret, clock);
    }

    /** The signed event the fake hosted page triggers. */
    public SignedEvent completedEvent(String sessionRef, UUID paymentId) {
        byte[] body = SignedEvents.checkoutCompleted("evt_fake_" + UUID.randomUUID(), clock.instant(), sessionRef, paymentId, true);
        return new SignedEvent(body, SignedEvents.sign(body, webhookSecret, clock.instant()));
    }

    public record SignedEvent(byte[] body, String signature) {
        @Override
        public String toString() {
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    @Override
    public String toString() {
        return "FakePaymentProvider";
    }
}
