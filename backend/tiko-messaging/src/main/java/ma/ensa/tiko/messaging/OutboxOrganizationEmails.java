package ma.ensa.tiko.messaging;

import ma.ensa.tiko.context.OrganizationEmails;

import java.util.Map;

/**
 * A customer e-mail from queue-service or appointment-service: an EmailRequested event in the
 * service's own outbox, in the transaction of what caused it (a reminder marked sent, a booking).
 * platform-service stores it and delivers it. What the e-mail needs travels in the event and
 * nowhere else; the outbox forgets it a day after publishing.
 */
public class OutboxOrganizationEmails implements OrganizationEmails {

    private final Outbox outbox;

    public OutboxOrganizationEmails(Outbox outbox) {
        this.outbox = outbox;
    }

    @Override
    public void send(String organizationId, String recipient, String subject, String body) {
        outbox.add(EventTypes.EMAIL_REQUESTED, 1, organizationId, Map.of("recipient", recipient, "subject", subject, "body", body));
    }
}
