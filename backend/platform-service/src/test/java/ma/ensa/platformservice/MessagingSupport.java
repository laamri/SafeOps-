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

    /** queue- or appointment-service asks for a customer e-mail; everything is delivered. */
    public static EventEnvelope customerEmail(InMemoryMessageBus bus, OutboxRelay relay, UUID organization, String recipient, String subject, String body) {
        EventEnvelope event = EventEnvelope.of(EventTypes.EMAIL_REQUESTED, 1, organization.toString(),
                Map.of("recipient", recipient, "subject", subject, "body", body), Clock.systemUTC());
        bus.publish(event);
        bus.pump(relay);
        return event;
    }
}
