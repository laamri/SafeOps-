package ma.ensa.tiko.messaging;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.UUID;

/**
 * Idempotent consumers: before a handler runs, the event id is recorded for this consumer in
 * processed_event, IN THE SAME TRANSACTION as the handler's own writes. A second delivery of the
 * same event finds the record and does nothing. A handler that fails rolls back both: the event is
 * delivered again and processed once.
 *
 * <p>Table: processed_event(event_id, consumer, processed_at), primary key (event_id, consumer).
 */
public class ProcessedEvents {

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;

    public ProcessedEvents(JdbcClient jdbc, TransactionTemplate tx, Clock clock) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.clock = clock;
    }

    /** The handler, run once per event and consumer. */
    public MessageBus.EventHandler once(String consumer, MessageBus.EventHandler handler) {
        return (event, delivery) -> {
            try {
                tx.executeWithoutResult(status -> {
                    int recorded = jdbc.sql("INSERT INTO processed_event (event_id, consumer, processed_at) VALUES (?, ?, ?) ON CONFLICT DO NOTHING")
                            .params(event.id(), consumer, Timestamp.from(clock.instant())).update();
                    if (recorded == 0) {
                        return; // already processed: a duplicate delivery changes nothing
                    }
                    try {
                        handler.handle(event, delivery);
                    } catch (RuntimeException e) {
                        throw e;
                    } catch (Exception e) {
                        throw new HandlerFailure(e);
                    }
                });
            } catch (HandlerFailure e) {
                throw (Exception) e.getCause();
            }
        };
    }

    public boolean processed(String consumer, UUID eventId) {
        Long count = jdbc.sql("SELECT count(*) FROM processed_event WHERE event_id = ? AND consumer = ?").params(eventId, consumer)
                .query(Long.class).single();
        return count != null && count > 0;
    }

    private static final class HandlerFailure extends RuntimeException {
        HandlerFailure(Exception cause) {
            super(cause);
        }
    }
}
