package ma.ensa.appointmentservice;

import ma.ensa.tiko.messaging.EventTypes;
import ma.ensa.tiko.messaging.InMemoryMessageBus;
import ma.ensa.tiko.messaging.OutboxRelay;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * The customer e-mails this service asked for, in the tests: the EmailRequested events its outbox
 * published to the in-memory broker (the real path, not a stand-in for it).
 */
@Component
public class FakeEmails {

    public record Sent(String organizationId, String recipient, String template, java.util.Map<String, Object> params) {
        public String param(String key) {
            Object value = params.get(key);
            return value == null ? "" : String.valueOf(value);
        }
    }

    private final InMemoryMessageBus bus;
    private final OutboxRelay relay;

    public FakeEmails(InMemoryMessageBus bus, OutboxRelay relay) {
        this.bus = bus;
        this.relay = relay;
    }

    /** Everything requested since {@link #clear()}, in order. */
    public List<Sent> sent() {
        relay.drain();
        return bus.published(EventTypes.EMAIL_REQUESTED).stream()
                .map(e -> {
                    assert e.version() == 2 : "EmailRequested is version 2 (a template)";
                    @SuppressWarnings("unchecked")
                    java.util.Map<String, Object> params = (java.util.Map<String, Object>) e.payload().get("params");
                    return new Sent(e.organizationId(), e.text("recipient"), e.text("template"), params);
                }).toList();
    }

    public void clear() {
        relay.drain();
        bus.reset();
    }
}
