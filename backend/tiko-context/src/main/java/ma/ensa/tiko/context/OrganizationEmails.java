package ma.ensa.tiko.context;

/**
 * Sends an e-mail on behalf of an organization ("bientôt votre tour", appointment confirmations and
 * reminders). Asynchronous: implemented by tiko-messaging as an EmailRequested event in the
 * service's outbox, which platform-service stores and delivers (docs/MESSAGING.md).
 */
public interface OrganizationEmails {

    void send(String organizationId, String recipient, String subject, String body);
}
