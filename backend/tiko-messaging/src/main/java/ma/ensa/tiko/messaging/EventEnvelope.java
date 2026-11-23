package ma.ensa.tiko.messaging;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Every message between Tiko services. {@code id} identifies the event for its whole life: the
 * outbox row, every delivery, and the consumers' record of what they processed (duplicates are
 * recognized by it). {@code organizationId} is empty for platform-wide events.
 *
 * <p>The payload carries organization-level data. The one exception is an e-mail request, which
 * carries what that e-mail needs (recipient and the values of its template) and nothing else.
 */
public record EventEnvelope(UUID id, String type, int version, String organizationId, Instant occurredAt, Map<String, Object> payload) {

    public EventEnvelope {
        if (id == null || type == null || type.isBlank() || version < 1 || occurredAt == null) {
            throw new IllegalArgumentException("an event needs an id, a type, a version and a time");
        }
        organizationId = organizationId == null ? "" : organizationId;
        // a null value is kept (e.g. an invoice amount still to be confirmed): Map.copyOf would refuse it
        payload = payload == null ? Map.of() : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(payload));
    }

    public static EventEnvelope of(String type, int version, String organizationId, Map<String, Object> payload, Clock clock) {
        return new EventEnvelope(UUID.randomUUID(), type, version, organizationId, clock.instant(), payload);
    }

    /** A payload value as text (absent: empty). */
    public String text(String key) {
        Object value = payload.get(key);
        return value == null ? "" : String.valueOf(value);
    }
}
