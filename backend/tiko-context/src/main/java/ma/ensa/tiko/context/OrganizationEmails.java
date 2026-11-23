package ma.ensa.tiko.context;

/**
 * Sends an e-mail on behalf of an organization ("bientôt votre tour", appointment confirmations and
 * reminders). Asynchronous: implemented by tiko-messaging as an EmailRequested event in the
 * service's outbox, which platform-service stores and delivers (docs/MESSAGING.md).
 */
public interface OrganizationEmails {

    /**
     * @param template a customer template of the platform's French dictionary (e.g. "appointment.reminder")
     * @param params   its values (texts only)
     */
    void send(String organizationId, String recipient, String template, java.util.Map<String, String> params);
}
