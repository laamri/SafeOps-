package ma.ensa.tiko.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Publishes what the outbox holds, oldest first, at least once: an event published and not yet
 * marked (a crash between the two) is published again, and consumers recognize it by its id.
 * Rows are locked FOR UPDATE SKIP LOCKED, so several instances of a service can relay together.
 * When the broker refuses an event, the round stops and the event waits for the next one.
 * Published rows are deleted after the retention delay: an e-mail request holds a customer's
 * address and must not stay longer than that.
 */
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    /** Runs the relay's database work as the outbox relay (row-level security: only that role reads the outbox). */
    public interface Scope {
        <T> T run(Supplier<T> work);

        Scope NONE = new Scope() {
            @Override
            public <T> T run(Supplier<T> work) {
                return work.get();
            }
        };
    }

    public record Result(int published, int failed, int deleted) {
    }

    private record Row(UUID id, String type, int version, String organizationId, Instant occurredAt, String payload) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final MessageBus bus;
    private final EventCodec codec;
    private final Clock clock;
    private final Scope scope;
    private final int batchSize;
    private final Duration retention;

    public OutboxRelay(JdbcClient jdbc, TransactionTemplate tx, MessageBus bus, EventCodec codec, Clock clock, Scope scope,
                       int batchSize, Duration retention) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.bus = bus;
        this.codec = codec;
        this.clock = clock;
        this.scope = scope;
        this.batchSize = batchSize;
        this.retention = retention;
    }

    /** One round: publishes up to one batch, then forgets what was published long enough ago. */
    public Result relayOnce() {
        return tx.execute(status -> scope.run(() -> {
            List<Row> rows = jdbc.sql("""
                            SELECT id, type, version, organization_id, occurred_at, payload FROM event_outbox
                            WHERE published_at IS NULL ORDER BY seq LIMIT ? FOR UPDATE SKIP LOCKED""")
                    .param(batchSize)
                    .query((rs, i) -> new Row((UUID) rs.getObject(1), rs.getString(2), rs.getInt(3), rs.getString(4),
                            rs.getTimestamp(5).toInstant(), rs.getString(6)))
                    .list();
            int published = 0;
            int failed = 0;
            for (Row row : rows) {
                EventEnvelope event = new EventEnvelope(row.id(), row.type(), row.version(), row.organizationId(), row.occurredAt(),
                        codec.payload(row.payload()));
                try {
                    bus.publish(event);
                } catch (RuntimeException e) {
                    jdbc.sql("UPDATE event_outbox SET attempts = attempts + 1, last_error = ? WHERE id = ?")
                            .params(truncate(e.getMessage()), row.id()).update();
                    failed++;
                    log.warn("outbox: {} {} not published, kept for the next round: {}", row.type(), row.id(), e.getMessage());
                    break; // the broker is unavailable: keep the order, try again next round
                }
                jdbc.sql("UPDATE event_outbox SET published_at = ?, attempts = attempts + 1, last_error = NULL WHERE id = ?")
                        .params(Timestamp.from(clock.instant()), row.id()).update();
                published++;
            }
            int deleted = jdbc.sql("DELETE FROM event_outbox WHERE published_at IS NOT NULL AND published_at < ?")
                    .param(Timestamp.from(clock.instant().minus(retention))).update();
            return new Result(published, failed, deleted);
        }));
    }

    /** Relays until the outbox is empty or the broker refuses (tests, shutdown). @return events published */
    public int drain() {
        int total = 0;
        while (true) {
            Result r = relayOnce();
            total += r.published();
            if (r.published() == 0 || r.failed() > 0) {
                return total;
            }
        }
    }

    /** How many events wait (unpublished), for monitoring. */
    public long waiting() {
        Long count = tx.execute(status -> scope.run(() -> jdbc.sql("SELECT count(*) FROM event_outbox WHERE published_at IS NULL")
                .query(Long.class).single()));
        return count == null ? 0 : count;
    }

    private static String truncate(String message) {
        String m = message == null ? "error" : message;
        return m.length() > 500 ? m.substring(0, 500) : m;
    }
}
