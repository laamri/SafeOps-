package ma.ensa.platformservice.email;

import ma.ensa.platformservice.config.PlatformProperties;
import ma.ensa.tiko.messaging.EventTypes;
import ma.ensa.tiko.messaging.MessageBus;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.javamail.JavaMailSender;

import java.time.Duration;
import java.util.Set;

/**
 * E-mail delivery: platform.email.mode = fake (default: nothing leaves the platform) or smtp (the
 * SMTP server of the environment). Retries: platform.email.max-attempts (5), the first after
 * platform.email.first-retry (30 s), then x3, at most 30 minutes apart; then FAILED.
 */
@Configuration(proxyBeanMethods = false)
public class EmailConfiguration {

    @Bean
    @ConditionalOnProperty(name = "platform.email.mode", havingValue = "smtp")
    EmailDelivery.MailTransport smtpMailTransport(JavaMailSender mail, PlatformProperties properties) {
        return new SmtpMailTransport(mail, properties.email().from());
    }

    @Bean
    @ConditionalOnProperty(name = "platform.email.mode", havingValue = "fake", matchIfMissing = true)
    EmailDelivery.MailTransport fakeMailTransport() {
        return new SimulatedMailTransport();
    }

    @Bean
    MessageBus.Subscription emailDeliverySubscription(EmailDelivery delivery, PlatformProperties properties) {
        PlatformProperties.Email email = properties.email();
        MessageBus.RetryPolicy retry = new MessageBus.RetryPolicy(email.maxAttempts(), email.firstRetry(), 3, Duration.ofMinutes(30));
        return new MessageBus.Subscription(EmailDelivery.QUEUE, Set.of(EventTypes.EMAIL_QUEUED), EmailDelivery.QUEUE, delivery::handle, retry);
    }
}
