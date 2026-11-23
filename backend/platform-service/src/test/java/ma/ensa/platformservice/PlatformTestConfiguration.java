package ma.ensa.platformservice;

import ma.ensa.platformservice.config.PlatformConfiguration;
import ma.ensa.platformservice.email.EmailSender;
import ma.ensa.platformservice.email.OutboxEmailSender;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Test doubles: accounts in memory, a frozen clock (2026-11-21 in Casablanca), and an e-mail
 * sender that can be told to fail, to check that a failed signup leaves nothing behind.
 */
@TestConfiguration
public class PlatformTestConfiguration {

    public static final Instant NOW = Instant.parse("2026-11-21T10:00:00Z");
    public static final AtomicBoolean EMAIL_FAILS = new AtomicBoolean(false);

    @Bean
    @Primary
    TestIdentityProvider testIdentityProvider() {
        return new TestIdentityProvider();
    }

    /** Fixed at NOW; a test may move it, the base class puts it back before each test. */
    public static final MutableClock CLOCK = new MutableClock(NOW, PlatformConfiguration.ZONE);

    @Bean
    @Primary
    Clock testClock() {
        return CLOCK;
    }

    /** The e-mail transport (SMTP in production) can be told to fail: delivery retries, then FAILED. */
    public static final AtomicBoolean TRANSPORT_FAILS = new AtomicBoolean(false);

    @Bean
    @Primary
    ma.ensa.platformservice.email.EmailDelivery.MailTransport switchableTransport() {
        ma.ensa.platformservice.email.SimulatedMailTransport simulated = new ma.ensa.platformservice.email.SimulatedMailTransport();
        return (recipient, subject, body) -> {
            if (TRANSPORT_FAILS.get()) {
                throw new IllegalStateException("simulated SMTP failure");
            }
            simulated.deliver(recipient, subject, body);
        };
    }

    @Bean
    @Primary
    EmailSender switchableEmailSender(OutboxEmailSender outbox) {
        return (organizationId, recipient, subject, body) -> {
            if (EMAIL_FAILS.get()) {
                throw new IllegalStateException("simulated outbox failure");
            }
            outbox.send(organizationId, recipient, subject, body);
        };
    }
}
