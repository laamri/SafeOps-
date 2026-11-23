package ma.ensa.tiko.messaging;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The fake broker of the tests: same contract as RabbitMQ (one queue per subscription, at least
 * once, retries, then a dead-letter queue), but in memory and driven by the test: nothing is
 * delivered until {@link #deliverAll()}. It can also be "down" (publish refused), deliver an event
 * twice, or crash a consumer after it handled an event and before the acknowledgement.
 */
public class InMemoryMessageBus implements MessageBus {

    public record DeadLetter(String queue, EventEnvelope event, int attempts, String error) {
    }

    private record Pending(Subscription subscription, EventEnvelope event, int attempt) {
    }

    private final List<Subscription> subscriptions = new CopyOnWriteArrayList<>();
    private final Deque<Pending> pending = new ArrayDeque<>();
    private final List<EventEnvelope> published = new CopyOnWriteArrayList<>();
    private final List<DeadLetter> deadLetters = new CopyOnWriteArrayList<>();
    private final Map<String, Integer> crashes = new ConcurrentHashMap<>();
    private volatile boolean down;

    @Override
    public synchronized void publish(EventEnvelope event) {
        if (down) {
            throw new BrokerUnavailableException("broker down (test)", null);
        }
        published.add(event);
        for (Subscription s : subscriptions) {
            if (s.types().contains(event.type())) {
                pending.add(new Pending(s, event, 1));
            }
        }
    }

    @Override
    public void subscribe(Subscription subscription) {
        subscriptions.removeIf(s -> s.queue().equals(subscription.queue()));
        subscriptions.add(subscription);
    }

    /**
     * Delivers everything waiting, retries included (their delay is not waited for), until nothing
     * is left. @return the number of deliveries made
     */
    public synchronized int deliverAll() {
        int deliveries = 0;
        while (!pending.isEmpty()) {
            Pending next = pending.poll();
            deliveries++;
            Subscription s = next.subscription();
            try {
                s.handler().handle(next.event(), new Delivery(next.attempt(), s.retry().maxAttempts()));
                Integer crash = crashes.get(s.queue());
                if (crash != null && crash > 0) {
                    // handled, then the consumer died before acknowledging: the broker delivers it again
                    crashes.put(s.queue(), crash - 1);
                    pending.add(next);
                }
            } catch (Exception e) {
                if (next.attempt() < s.retry().maxAttempts()) {
                    pending.add(new Pending(s, next.event(), next.attempt() + 1));
                } else {
                    deadLetters.add(new DeadLetter(s.queue(), next.event(), next.attempt(), String.valueOf(e.getMessage())));
                }
            }
        }
        return deliveries;
    }

    /**
     * Tests: relays every outbox and delivers, again and again, until nothing moves (a consumer may
     * write new events, e.g. an e-mail request becomes a queued e-mail). @return deliveries made
     */
    public int pump(OutboxRelay... relays) {
        int deliveries = 0;
        for (int round = 0; round < 50; round++) {
            int published = 0;
            for (OutboxRelay relay : relays) {
                published += relay.drain();
            }
            int delivered = deliverAll();
            deliveries += delivered;
            if (published == 0 && delivered == 0) {
                return deliveries;
            }
        }
        throw new IllegalStateException("messages still moving after 50 rounds");
    }

    /** At least once: the broker hands this event to its queues once more. */
    public synchronized void redeliver(EventEnvelope event) {
        for (Subscription s : subscriptions) {
            if (s.types().contains(event.type())) {
                pending.add(new Pending(s, event, 1));
            }
        }
    }

    /** The consumer of {@code queue} dies after handling its next {@code times} event(s), before the acknowledgement. */
    public void crashAfterHandling(String queue, int times) {
        crashes.put(queue, times);
    }

    public void setDown(boolean down) {
        this.down = down;
    }

    public List<EventEnvelope> published() {
        return List.copyOf(published);
    }

    public List<EventEnvelope> published(String type) {
        return published.stream().filter(e -> e.type().equals(type)).toList();
    }

    public List<DeadLetter> deadLetters() {
        return List.copyOf(deadLetters);
    }

    public synchronized int waiting() {
        return pending.size();
    }

    /** Between tests: nothing published, nothing waiting, nothing dead, broker up (subscriptions stay). */
    public synchronized void reset() {
        pending.clear();
        published.clear();
        deadLetters.clear();
        crashes.clear();
        down = false;
    }
}
