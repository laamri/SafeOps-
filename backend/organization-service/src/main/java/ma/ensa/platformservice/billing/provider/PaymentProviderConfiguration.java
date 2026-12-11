package ma.ensa.platformservice.billing.provider;

import ma.ensa.platformservice.config.PlatformProperties;
import ma.ensa.platformservice.signup.Tokens;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.util.Locale;

/**
 * Picks the payment provider: platform.payments.provider = auto (default), fake or stripe.
 * "auto" uses Stripe when both Stripe keys are present, else the fake provider, so the stack
 * always starts. "stripe" without valid TEST keys stops the service at startup.
 */
@Configuration
public class PaymentProviderConfiguration {

    private static final Logger log = LoggerFactory.getLogger(PaymentProviderConfiguration.class);

    @Bean
    PaymentProvider paymentProvider(PlatformProperties properties, Clock clock) {
        PlatformProperties.Payments payments = properties.payments();
        String choice = payments.provider() == null ? "auto" : payments.provider().trim().toLowerCase(Locale.ROOT);
        PlatformProperties.Stripe stripe = payments.stripe();
        boolean stripeKeys = stripe != null && notBlank(stripe.secretKey()) && notBlank(stripe.webhookSecret());
        PaymentProvider provider;
        if ("stripe".equals(choice) || ("auto".equals(choice) && stripeKeys)) {
            provider = new StripePaymentProvider(stripe == null ? null : stripe.secretKey(), stripe == null ? null : stripe.webhookSecret(),
                    RestClient.builder(), stripe == null || !notBlank(stripe.apiUrl()) ? "https://api.stripe.com" : stripe.apiUrl(), clock);
        } else if ("fake".equals(choice) || "auto".equals(choice)) {
            String secret = notBlank(payments.fakeWebhookSecret()) ? payments.fakeWebhookSecret() : Tokens.newToken();
            provider = new FakePaymentProvider(secret, properties.publicUrl(), clock);
        } else {
            throw new IllegalStateException("platform.payments.provider must be auto, fake or stripe");
        }
        // the provider's name only, never a key
        log.info("payment provider: {}", provider.code());
        return provider;
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}
