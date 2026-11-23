package ma.ensa.tiko.messaging;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.testcontainers.rabbitmq.RabbitMQContainer;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Step 3.2, against a real RabbitMQ (the image of docker-compose): delivery by event type, retries
 * with their delay, the dead-letter queue after the last attempt, and a broker that is down.
 */
class RabbitMessageBusTest {

    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.1-management-alpine");
    static CachingConnectionFactory connections;
    static RabbitMessageBus bus;

    @BeforeAll
    static void broker() {
        RABBIT.start();
        connections = new CachingConnectionFactory(RABBIT.getHost(), RABBIT.getAmqpPort());
        connections.setUsername(RABBIT.getAdminUsername());
        connections.setPassword(RABBIT.getAdminPassword());
        bus = new RabbitMessageBus(connections, new EventCodec());
        bus.start();
    }

    @AfterAll
    static void stop() {
        bus.stop();
        connections.destroy();
        RABBIT.stop();
    }

    static EventEnvelope event(String type) {
        return EventEnvelope.of(type, 1, "org-a", Map.of("n", 1), Clock.systemUTC());
    }

    static void waitFor(java.util.function.BooleanSupplier condition, String what) throws InterruptedException {
        long until = System.currentTimeMillis() + 20_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > until) {
                throw new AssertionError("timed out waiting for " + what);
            }
            Thread.sleep(100);
        }
    }

    @Test
    void anEventReachesTheQueuesBoundToItsType() throws Exception {
        List<String> audit = new CopyOnWriteArrayList<>();
        bus.subscribe(new MessageBus.Subscription("test.audit", Set.of(EventTypes.AUDIT_RECORDED), null, (e, d) -> audit.add(e.id().toString()), null));
        EventEnvelope sent = event(EventTypes.AUDIT_RECORDED);
        bus.publish(sent);
        bus.publish(event(EventTypes.INVOICE_ISSUED)); // nobody bound: the broker drops it
        waitFor(() -> audit.size() == 1, "the audit event");
        assertThat(audit).containsExactly(sent.id().toString());
    }

    @Test
    void aFailingEventIsRetriedWithItsDelayThenDeadLettered() throws Exception {
        List<Integer> attempts = new CopyOnWriteArrayList<>();
        bus.subscribe(new MessageBus.Subscription("test.email", Set.of(EventTypes.EMAIL_QUEUED), null, (e, d) -> {
            attempts.add(d.attempt());
            throw new IllegalStateException("SMTP refused");
        }, new MessageBus.RetryPolicy(3, Duration.ofMillis(300), 2, Duration.ofSeconds(2))));
        long start = System.currentTimeMillis();
        bus.publish(event(EventTypes.EMAIL_QUEUED));
        waitFor(() -> bus.count("test.email.dlq") == 1, "the dead-letter queue");
        assertThat(attempts).containsExactly(1, 2, 3);
        assertThat(System.currentTimeMillis() - start).as("the retries waited 300 + 600 ms").isGreaterThanOrEqualTo(900);
        // what a person inspecting the dead letter sees: the event, its attempts and the last error
        Message dead = new RabbitTemplate(connections).receive("test.email.dlq", 5000);
        assertThat(dead).isNotNull();
        assertThat(dead.getMessageProperties().getHeaders()).containsEntry(RabbitMessageBus.ATTEMPT, 3).containsEntry(RabbitMessageBus.ERROR, "SMTP refused");
        assertThat(new EventCodec().decode(dead.getBody()).type()).isEqualTo(EventTypes.EMAIL_QUEUED);
    }

    @Test
    void aBrokerThatIsDownRefusesThePublication() {
        CachingConnectionFactory nowhere = new CachingConnectionFactory("127.0.0.1", 1);
        RabbitMessageBus down = new RabbitMessageBus(nowhere, new EventCodec());
        assertThatThrownBy(() -> down.publish(event(EventTypes.AUDIT_RECORDED))).isInstanceOf(MessageBus.BrokerUnavailableException.class);
        nowhere.destroy();
    }
}
