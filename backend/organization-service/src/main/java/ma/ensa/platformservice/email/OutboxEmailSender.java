package ma.ensa.platformservice.email;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * The message is stored in email_outbox (in the caller's transaction); SmtpOutboxDispatch delivers it
 * after commit when SMTP is configured, otherwise it stays there (simulated). The log line names the recipient and subject only, never the body (it holds tokens).
 */
@Component
public class OutboxEmailSender implements EmailSender {

    private static final Logger log = LoggerFactory.getLogger(OutboxEmailSender.class);

    private final JdbcClient jdbc;
    private final Clock clock;

    public OutboxEmailSender(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public void send(UUID organizationId, String senderName, String recipient, String subject, String body) {
        jdbc.sql("INSERT INTO email_outbox (id, organization_id, sender_name, recipient, subject, body, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)")
                .params(UUID.randomUUID(), organizationId, senderName, recipient, subject, body, OffsetDateTime.now(clock))
                .update();
        log.info("simulated e-mail to {}: {}", recipient, subject);
    }
}
