package ma.ensa.tiko.messaging;

import java.time.Duration;
import java.util.Set;

/**
 * Where events travel: RabbitMQ in the running stack (RabbitMessageBus), an in-memory fake
 * broker in the tests ({@link InMemoryMessageBus}). Delivery is at least once: a consumer may see
 * the same event twice, and {@link ProcessedEvents} makes the second time a no-op.
 */
public interface MessageBus {

    /** @throws BrokerUnavailableException the event was NOT accepted (the outbox keeps it and tries again) */
    void publish(EventEnvelope event);

    /** A durable queue receiving the given event types; failures are retried, then dead-lettered. */
    void subscribe(Subscription subscription);

    /** What a consumer is handed. attempt: 1 for the first delivery. */
    record Delivery(int attempt, int maxAttempts) {
        public boolean lastAttempt() {
            return attempt >= maxAttempts;
        }
    }

    @FunctionalInterface
    interface EventHandler {
        /** Throwing means "not processed": the event is delivered again later, or dead-lettered after the last attempt. */
        void handle(EventEnvelope event, Delivery delivery) throws Exception;
    }

    /** Retries with a growing delay: first, first x multiplier, ... capped at max. */
    record RetryPolicy(int maxAttempts, Duration firstDelay, double multiplier, Duration maxDelay) {

        public static final RetryPolicy DEFAULT = new RetryPolicy(5, Duration.ofSeconds(2), 3, Duration.ofMinutes(5));

        public RetryPolicy {
            if (maxAttempts < 1) {
                throw new IllegalArgumentException("at least one attempt");
            }
        }

        /** The delay before attempt {@code next} (2, 3, ...). */
        public Duration delayBefore(int next) {
            double millis = firstDelay.toMillis() * Math.pow(multiplier, Math.max(0, next - 2));
            return Duration.ofMillis((long) Math.min(millis, maxDelay.toMillis()));
        }
    }

    /**
     * @param queue    durable queue name, one per consumer (e.g. "platform.audit")
     * @param types    the event types it receives
     * @param consumer the name its processed events are recorded under (usually the queue name)
     */
    record Subscription(String queue, Set<String> types, String consumer, EventHandler handler, RetryPolicy retry) {
        public Subscription {
            types = Set.copyOf(types);
            retry = retry == null ? RetryPolicy.DEFAULT : retry;
            consumer = consumer == null || consumer.isBlank() ? queue : consumer;
        }
    }

    class BrokerUnavailableException extends RuntimeException {
        public BrokerUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
