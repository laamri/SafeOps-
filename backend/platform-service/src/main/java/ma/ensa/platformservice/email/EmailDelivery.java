package ma.ensa.platformservice.email;

import ma.ensa.platformservice.billing.Platform;
import ma.ensa.tiko.messaging.EventEnvelope;
import ma.ensa.tiko.messaging.EventTypes;
import ma.ensa.tiko.messaging.MessageBus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Set;
import java.util.UUID;

/**
 * Delivers a queued e-mail (consumer of EmailQueued, queue platform.email). Already SENT: nothing
 * to do (a duplicate delivery). A transport failure is thrown: the broker delivers the event again
 * later; after the last attempt the e-mail is marked FAILED (visible to the provider) and the event
 * goes to the dead-letter queue.
 */
@Component
public class EmailDelivery {

    public static final String QUEUE = "platform.email";
    private static final Logger log = LoggerFactory.getLogger(EmailDelivery.class);

    /** How an e-mail leaves the platform. */
    public interface MailTransport {
        void deliver(String recipient, String subject, String body) throws Exception;
    }

    record Email(UUID id, String recipient, String subject, String body, String status) {
    }

    private final JdbcClient jdbc;
    private final Platform platform;
    private final MailTransport transport;
    private final Clock clock;
    private final org.springframework.transaction.support.TransactionTemplate own;

    public EmailDelivery(JdbcClient jdbc, Platform platform, MailTransport transport, Clock clock,
                         org.springframework.transaction.PlatformTransactionManager transactions) {
        this.own = new org.springframework.transaction.support.TransactionTemplate(transactions);
        this.own.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.jdbc = jdbc;
        this.platform = platform;
        this.transport = transport;
        this.clock = clock;
    }

    public void handle(EventEnvelope event, MessageBus.Delivery delivery) throws Exception {
        UUID id = UUID.fromString(event.text("emailId"));
        Email email = platform.run(() -> jdbc.sql("SELECT id, recipient, subject, body, status FROM email_outbox WHERE id = ?").param(id)
                .query((rs, i) -> new Email((UUID) rs.getObject(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5)))
                .optional().orElse(null));
        if (email == null || "SENT".equals(email.status())) {
            return; // purged since, or already delivered
        }
        try {
            transport.deliver(email.recipient(), email.subject(), email.body());
        } catch (Exception e) {
            String error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            // recorded in its own transaction: the consumer's transaction rolls back with the failure
            own.executeWithoutResult(s -> platform.run(() -> jdbc.sql("UPDATE email_outbox SET attempts = ?, last_error = ?, status = ? WHERE id = ?")
                    .params(delivery.attempt(), error.length() > 500 ? error.substring(0, 500) : error,
                            delivery.lastAttempt() ? "FAILED" : "QUEUED", id).update()));
            throw e;
        }
        platform.run(() -> jdbc.sql("UPDATE email_outbox SET status = 'SENT', sent_at = ?, attempts = ?, last_error = NULL WHERE id = ?")
                .params(OffsetDateTime.now(clock), delivery.attempt(), id).update());
        log.info("e-mail {} delivered (attempt {})", id, delivery.attempt());
    }

    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    static class Wiring {
        @Bean
        MessageBus.Subscription emailDeliverySubscription(EmailDelivery delivery) {
            return new MessageBus.Subscription(QUEUE, Set.of(EventTypes.EMAIL_QUEUED), QUEUE, delivery::handle, null);
        }
    }
}
