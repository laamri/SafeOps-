package ma.ensa.tiko.messaging;

import org.springframework.jdbc.core.simple.JdbcClient;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.Map;

/**
 * The transactional outbox: an event is written to this service's own event_outbox table in the
 * SAME transaction as the business change it describes, so both commit or neither does. The
 * {@link OutboxRelay} publishes it afterwards. If the broker is down, events simply wait here.
 *
 * <p>Table (each service's Flyway migration creates it, see docs/MESSAGING.md):
 * event_outbox(seq, id, type, version, organization_id, occurred_at, payload, created_at,
 * published_at, attempts, last_error).
 */
public class Outbox {

    private final JdbcClient jdbc;
    private final EventCodec codec;
    private final Clock clock;

    public Outbox(JdbcClient jdbc, EventCodec codec, Clock clock) {
        this.jdbc = jdbc;
        this.codec = codec;
        this.clock = clock;
    }

    /** Records the event in the current transaction. @return the event, with its id */
    public EventEnvelope add(String type, int version, String organizationId, Map<String, Object> payload) {
        return add(EventEnvelope.of(type, version, organizationId, payload, clock));
    }

    public EventEnvelope add(EventEnvelope event) {
        jdbc.sql("""
                        INSERT INTO event_outbox (id, type, version, organization_id, occurred_at, payload, created_at, attempts)
                        VALUES (?, ?, ?, ?, ?, ?, ?, 0)""")
                .params(event.id(), event.type(), event.version(), event.organizationId(), Timestamp.from(event.occurredAt()),
                        codec.payloadJson(event), Timestamp.from(clock.instant()))
                .update();
        return event;
    }
}
