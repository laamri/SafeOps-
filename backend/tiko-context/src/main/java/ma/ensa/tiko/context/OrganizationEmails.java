package ma.ensa.tiko.context;

/**
 * Sends an e-mail on behalf of an organization through the platform's e-mail outbox (the one
 * EmailSender of the platform). Used for "bientôt votre tour" and appointment reminders.
 * Implemented over HTTP by {@link HttpOrganizationEmails}.
 */
public interface OrganizationEmails {

    void send(String organizationId, String recipient, String subject, String body);
}
