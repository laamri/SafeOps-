package ma.ensa.platformservice;

import ma.ensa.tiko.messaging.EventEnvelope;
import ma.ensa.tiko.messaging.EventTypes;
import ma.ensa.tiko.messaging.InMemoryMessageBus;
import ma.ensa.tiko.messaging.OutboxRelay;

import java.time.Clock;
import java.util.Map;
import java.util.UUID;

/** What the other services send, in the tests: their events arrive on the in-memory broker. */
public final class MessagingSupport {

    private MessagingSupport() {
    }

    /** queue- or appointment-service asks for a customer e-mail (version 2: a template); everything is delivered. */
    public static EventEnvelope customerEmail(InMemoryMessageBus bus, OutboxRelay relay, UUID organization, String recipient, String template,
                                              Map<String, String> params) {
        EventEnvelope event = EventEnvelope.of(EventTypes.EMAIL_REQUESTED, 2, organization.toString(),
                Map.of("recipient", recipient, "template", template, "params", params), Clock.systemUTC());
        bus.publish(event);
        bus.pump(relay);
        return event;
    }
}
