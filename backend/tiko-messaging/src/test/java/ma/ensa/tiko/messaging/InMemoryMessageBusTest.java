package ma.ensa.tiko.messaging;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Step 3.1: the fake broker behaves like the real one (routing, retries, dead letters, outages). */
class InMemoryMessageBusTest {

    final InMemoryMessageBus bus = new InMemoryMessageBus();
    final MessageBus.RetryPolicy threeTimes = new MessageBus.RetryPolicy(3, Duration.ofSeconds(1), 2, Duration.ofSeconds(10));

    static EventEnvelope event(String type) {
        return EventEnvelope.of(type, 1, "org-a", Map.of("k", "v"), Clock.systemUTC());
    }

    @Test
    void eachQueueGetsTheTypesItSubscribedTo() {
        List<String> audit = new ArrayList<>();
        List<String> email = new ArrayList<>();
        bus.subscribe(new MessageBus.Subscription("platform.audit", Set.of(EventTypes.AUDIT_RECORDED), null, (e, d) -> audit.add(e.type()), threeTimes));
        bus.subscribe(new MessageBus.Subscription("platform.email", Set.of(EventTypes.EMAIL_QUEUED, EventTypes.EMAIL_REQUESTED), null,
                (e, d) -> email.add(e.type()), threeTimes));
        bus.publish(event(EventTypes.AUDIT_RECORDED));
        bus.publish(event(EventTypes.EMAIL_REQUESTED));
        bus.publish(event(EventTypes.INVOICE_ISSUED)); // nobody listens: dropped, like an unbound routing key
        assertThat(bus.deliverAll()).isEqualTo(2);
        assertThat(audit).containsExactly(EventTypes.AUDIT_RECORDED);
        assertThat(email).containsExactly(EventTypes.EMAIL_REQUESTED);
    }

    @Test
    void aFailingConsumerIsRetriedThenDeadLettered() {
        List<Integer> attempts = new ArrayList<>();
        bus.subscribe(new MessageBus.Subscription("q", Set.of("T"), null, (e, d) -> {
            attempts.add(d.attempt());
            throw new IllegalStateException("smtp down");
        }, threeTimes));
        bus.publish(event("T"));
        bus.deliverAll();
        assertThat(attempts).containsExactly(1, 2, 3);
        assertThat(bus.deadLetters()).singleElement().satisfies(d -> {
            assertThat(d.queue()).isEqualTo("q");
            assertThat(d.attempts()).isEqualTo(3);
            assertThat(d.error()).isEqualTo("smtp down");
        });
    }

    @Test
    void aConsumerThatRecoversIsNotDeadLettered() {
        List<Integer> attempts = new ArrayList<>();
        bus.subscribe(new MessageBus.Subscription("q", Set.of("T"), null, (e, d) -> {
            attempts.add(d.attempt());
            if (d.attempt() < 2) {
                throw new IllegalStateException("once");
            }
        }, threeTimes));
        bus.publish(event("T"));
        bus.deliverAll();
        assertThat(attempts).containsExactly(1, 2);
        assertThat(bus.deadLetters()).isEmpty();
    }

    @Test
    void aBrokerDownRefusesToPublish() {
        bus.setDown(true);
        assertThatThrownBy(() -> bus.publish(event("T"))).isInstanceOf(MessageBus.BrokerUnavailableException.class);
        assertThat(bus.published()).isEmpty();
    }

    @Test
    void theRetryDelayGrowsAndIsCapped() {
        assertThat(threeTimes.delayBefore(2)).isEqualTo(Duration.ofSeconds(1));
        assertThat(threeTimes.delayBefore(3)).isEqualTo(Duration.ofSeconds(2));
        assertThat(threeTimes.delayBefore(9)).isEqualTo(Duration.ofSeconds(10));
    }

    @Test
    void theEnvelopeTravelsAsJson() {
        EventCodec codec = new EventCodec();
        EventEnvelope sent = EventEnvelope.of(EventTypes.INVOICE_ISSUED, 2, "org-a", Map.of("number", "F-2026-001", "amountMinor", 4900), Clock.systemUTC());
        EventEnvelope received = codec.decode(codec.encode(sent));
        assertThat(received.id()).isEqualTo(sent.id());
        assertThat(received.type()).isEqualTo(sent.type());
        assertThat(received.version()).isEqualTo(2);
        assertThat(received.organizationId()).isEqualTo("org-a");
        assertThat(received.occurredAt()).isEqualTo(sent.occurredAt());
        assertThat(received.text("number")).isEqualTo("F-2026-001");
        assertThat(new String(codec.encode(sent))).contains("\"organization_id\"").contains("\"occurred_at\"");
    }

    @Test
    void aNullValueTravelsAsNull() {
        java.util.Map<String, Object> payload = new java.util.HashMap<>();
        payload.put("amountMinor", null);
        EventCodec codec = new EventCodec();
        EventEnvelope received = codec.decode(codec.encode(EventEnvelope.of(EventTypes.INVOICE_ISSUED, 1, "org-a", payload, Clock.systemUTC())));
        assertThat(received.payload()).containsEntry("amountMinor", null);
    }
}
