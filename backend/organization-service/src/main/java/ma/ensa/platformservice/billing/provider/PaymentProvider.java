package ma.ensa.platformservice.billing.provider;

import java.time.Instant;
import java.util.UUID;

/**
 * Where the money is taken. Two implementations: {@link FakePaymentProvider} (default: tests, and
 * any stack without provider keys) and {@link StripePaymentProvider} (Stripe TEST mode only).
 * <p>
 * The platform never sees, stores or logs card data: the customer pays on the provider's hosted
 * page, and the platform learns the outcome from a signed event (webhook), never from the browser.
 * <p>
 * An accounting system (for example an Odoo connector) is NOT a payment provider: it would listen
 * to the platform's own billing events (invoice issued, payment applied), see BillingEvents.
 */
public interface PaymentProvider {

    /** FAKE or STRIPE, as stored in subscription.provider and payment.provider. */
    String code();

    /** Opens a hosted checkout for one payment. */
    Checkout startCheckout(CheckoutRequest request);

    /**
     * Checks the signature over the RAW request body (as received, byte for byte), then reads the
     * event. A bad, missing or too old signature throws {@link InvalidSignatureException}.
     */
    ProviderEvent verify(byte[] rawBody, String signatureHeader);

    /**
     * @param amountMinor in centimes; null while the plan price is not decided (the fake provider
     *                    accepts it, Stripe refuses it)
     */
    record CheckoutRequest(UUID paymentId, UUID organizationId, String description, Integer amountMinor, String currency,
                           String successUrl, String cancelUrl) {
    }

    /** @param providerRef the provider's checkout id; redirectUrl where to send the browser */
    record Checkout(String providerRef, String redirectUrl) {
    }

    /**
     * What a verified event says. Only "checkout completed and paid" changes anything.
     *
     * @param paymentId the platform's payment id, as given to the provider at checkout (metadata)
     */
    record ProviderEvent(String id, String type, Instant createdAt, String providerRef, boolean paid, UUID paymentId) {

        public static final String CHECKOUT_COMPLETED = "checkout.session.completed";

        public boolean isCheckoutCompleted() {
            return CHECKOUT_COMPLETED.equals(type);
        }
    }

    class InvalidSignatureException extends RuntimeException {
        public InvalidSignatureException(String message) {
            super(message);
        }
    }

    class ProviderUnavailableException extends RuntimeException {
        public ProviderUnavailableException(String message) {
            super(message);
        }
    }
}
