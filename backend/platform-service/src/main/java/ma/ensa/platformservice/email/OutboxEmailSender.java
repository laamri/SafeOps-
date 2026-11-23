package ma.ensa.platformservice.email;

import ma.ensa.tiko.messaging.EventTypes;
import ma.ensa.tiko.messaging.Outbox;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;

/**
 * The e-mail is stored in email_outbox (status QUEUED) and an EmailQueued event in the outbox, both
 * in the caller's transaction: a rolled-back signup sends nothing. Delivery happens afterwards,
 * through the broker ({@link EmailDelivery}); a delivery failure never undoes what caused the e-mail.
 */
@Component
public class OutboxEmailSender implements EmailSender {

    private final JdbcClient jdbc;
    private final Outbox outbox;
    private final Clock clock;

    public OutboxEmailSender(JdbcClient jdbc, Outbox outbox, Clock clock) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.clock = clock;
    }

    @Override
    public void send(UUID organizationId, String recipient, String subject, String body) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO email_outbox (id, organization_id, recipient, subject, body, created_at, status) VALUES (?, ?, ?, ?, ?, ?, 'QUEUED')")
                .params(id, organizationId, recipient, subject, body, OffsetDateTime.now(clock))
                .update();
        outbox.add(EventTypes.EMAIL_QUEUED, 1, organizationId.toString(), Map.of("emailId", id.toString()));
    }
}
