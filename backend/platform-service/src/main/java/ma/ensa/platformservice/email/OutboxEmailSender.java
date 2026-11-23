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
 * The e-mail is written from its template, stored in email_outbox (status QUEUED) and announced by
 * an EmailQueued event, all in the caller's transaction: a rolled-back signup sends nothing.
 * Delivery happens afterwards, through the broker ({@link EmailDelivery}); the event carries the
 * e-mail's id only, never its address or content.
 */
@Component
public class OutboxEmailSender implements EmailSender {

    private final JdbcClient jdbc;
    private final Outbox outbox;
    private final EmailTemplates templates;
    private final Clock clock;

    public OutboxEmailSender(JdbcClient jdbc, Outbox outbox, EmailTemplates templates, Clock clock) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.templates = templates;
        this.clock = clock;
    }

    @Override
    public void send(UUID organizationId, String recipient, String template, Map<String, String> params) {
        EmailTemplates.Rendered email = templates.render(template, params);
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO email_outbox (id, organization_id, recipient, subject, body, created_at, status, template)
                        VALUES (?, ?, ?, ?, ?, ?, 'QUEUED', ?)""")
                .params(id, organizationId, recipient, email.subject(), email.body(), OffsetDateTime.now(clock), template)
                .update();
        outbox.add(EventTypes.EMAIL_QUEUED, 1, organizationId.toString(), Map.of("emailId", id.toString()));
    }
}
