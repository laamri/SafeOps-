package ma.ensa.tiko.messaging;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** The envelope as JSON, the same on the wire and in the outbox table. */
public class EventCodec {

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };

    private final JsonMapper json = JsonMapper.builder().build();

    public String payloadJson(EventEnvelope event) {
        return json.writeValueAsString(event.payload());
    }

    public Map<String, Object> payload(String payloadJson) {
        return payloadJson == null || payloadJson.isBlank() ? Map.of() : json.readValue(payloadJson, MAP);
    }

    public byte[] encode(EventEnvelope event) {
        Map<String, Object> wire = new LinkedHashMap<>();
        wire.put("id", event.id().toString());
        wire.put("type", event.type());
        wire.put("version", event.version());
        wire.put("organization_id", event.organizationId());
        wire.put("occurred_at", event.occurredAt().toString());
        wire.put("payload", event.payload());
        return json.writeValueAsString(wire).getBytes(StandardCharsets.UTF_8);
    }

    @SuppressWarnings("unchecked")
    public EventEnvelope decode(byte[] body) {
        Map<String, Object> wire = json.readValue(new String(body, StandardCharsets.UTF_8), MAP);
        return new EventEnvelope(UUID.fromString(String.valueOf(wire.get("id"))), String.valueOf(wire.get("type")),
                ((Number) wire.get("version")).intValue(), (String) wire.get("organization_id"),
                Instant.parse(String.valueOf(wire.get("occurred_at"))), (Map<String, Object>) wire.get("payload"));
    }
}
