package ma.ensa.platformservice.email;

import java.util.UUID;

/**
 * Sends an e-mail. Called inside the business transaction: an implementation must only record
 * the message (outbox) and let delivery happen after commit, so a rolled-back signup sends nothing.
 * Today only {@link OutboxEmailSender} exists.
 */
public interface EmailSender {

    default void send(UUID organizationId, String recipient, String subject, String body) {
        send(organizationId, null, recipient, subject, body);
    }

    /** senderName: display name shown to the recipient (the organization, for citizens); null for none. */
    void send(UUID organizationId, String senderName, String recipient, String subject, String body);
}
