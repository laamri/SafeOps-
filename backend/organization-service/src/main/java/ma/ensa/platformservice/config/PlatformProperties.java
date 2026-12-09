package ma.ensa.platformservice.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** platform.* settings. */
@ConfigurationProperties(prefix = "platform")
public record PlatformProperties(Keycloak keycloak, String publicUrl, Email email, Payments payments, Billing billing) {

    public PlatformProperties {
        payments = payments == null ? new Payments("auto", null, null) : payments;
        billing = billing == null ? new Billing(2, 2, 90, "") : billing;
    }

    public record Keycloak(String baseUrl, String realm, String clientId, String clientSecret) {
    }

    /** simulated = messages only land in the email_outbox table. */
    public record Email(boolean simulated) {
    }

    /**
     * @param provider          auto (Stripe when its keys are set, else fake), fake or stripe
     * @param fakeWebhookSecret the fake provider's signing secret (random per start when empty)
     */
    public record Payments(String provider, String fakeWebhookSecret, Stripe stripe) {
    }

    /** TEST mode keys, from the environment only. */
    public record Stripe(String secretKey, String webhookSecret, String apiUrl) {

        @Override
        public String toString() {
            return "Stripe[keys hidden]";
        }
    }

    /**
     * @param warningDays e-mail this many days before the due date (D-2)
     * @param graceDays   days of PAST_DUE after the due date before the suspension (suspended on D+graceDays+1)
     * @param purgeDays   data of a cancelled organization is purged this many days after the cancellation
     * @param provisionalPrices "ESSENTIEL:19900,PRO:49900": centimes used while the plan table has
     *                          no price (to try Stripe TEST mode); empty by default
     */
    public record Billing(int warningDays, int graceDays, int purgeDays, String provisionalPrices) {
    }
}
