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
    public void send(String organizationId, String recipient, String template, Map<String, String> params) {
        // version 2: a template of the platform's dictionary and its values (version 1 carried a written subject and body)
        outbox.add(EventTypes.EMAIL_REQUESTED, 2, organizationId, Map.of("recipient", recipient, "template", template, "params", Map.copyOf(params)));
    }
}
