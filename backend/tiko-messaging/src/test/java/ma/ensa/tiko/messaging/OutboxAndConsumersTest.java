package ma.ensa.tiko.messaging;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Step 3.1, against a real PostgreSQL: an event is in the outbox only if its transaction commits,
 * the relay publishes at least once and keeps events while the broker is down, and a consumer
 * processes an event once whatever happens (duplicates, a crash before the acknowledgement, a
 * failure and its retry).
 */
class OutboxAndConsumersTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    static JdbcClient jdbc;
    static TransactionTemplate tx;

    final InMemoryMessageBus bus = new InMemoryMessageBus();
    final Clock clock = Clock.fixed(Instant.parse("2026-11-24T10:00:00Z"), ZoneOffset.UTC);
    Outbox outbox;
    OutboxRelay relay;
    ProcessedEvents processed;

    @BeforeAll
    static void database() {
        POSTGRES.start();
        DriverManagerDataSource ds = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = JdbcClient.create(ds);
        tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        jdbc.sql("""
                CREATE TABLE event_outbox (seq bigint GENERATED ALWAYS AS IDENTITY, id uuid PRIMARY KEY, type varchar(64) NOT NULL, version int NOT NULL, organization_id varchar(64) NOT NULL,
                    occurred_at timestamptz NOT NULL, payload text NOT NULL, created_at timestamptz NOT NULL, published_at timestamptz,
                    attempts int NOT NULL DEFAULT 0, last_error varchar(500))""").update();
        jdbc.sql("CREATE TABLE processed_event (event_id uuid NOT NULL, consumer varchar(64) NOT NULL, processed_at timestamptz NOT NULL, PRIMARY KEY (event_id, consumer))").update();
        jdbc.sql("CREATE TABLE effect (id serial PRIMARY KEY, event_id uuid NOT NULL)").update();
    }

    @BeforeEach
    void setUp() {
        jdbc.sql("TRUNCATE event_outbox, processed_event, effect").update();
        EventCodec codec = new EventCodec();
        outbox = new Outbox(jdbc, codec, clock);
        relay = new OutboxRelay(jdbc, tx, bus, codec, clock, OutboxRelay.Scope.NONE, 2, Duration.ofDays(1));
        processed = new ProcessedEvents(jdbc, tx, clock);
    }

    long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    /** A consumer whose effect is a row: processed twice would mean two rows. */
    MessageBus.EventHandler recordEffect() {
        return (e, d) -> jdbc.sql("INSERT INTO effect (event_id) VALUES (?)").param(e.id()).update();
    }

    @Test
    void anEventExistsOnlyIfItsTransactionCommits() {
        tx.executeWithoutResult(s -> outbox.add("T", 1, "org-a", Map.of()));
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            outbox.add("T", 1, "org-a", Map.of());
            throw new IllegalStateException("the business change failed");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(count("SELECT count(*) FROM event_outbox")).isEqualTo(1);
    }

    @Test
    void theRelayPublishesInOrderAndMarksWhatItPublished() {
        List<String> order = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            String n = String.valueOf(i);
            tx.executeWithoutResult(s -> outbox.add("T", 1, "org-a", Map.of("n", n)));
        }
        bus.subscribe(new MessageBus.Subscription("q", Set.of("T"), null, (e, d) -> order.add(e.text("n")), null));
        assertThat(relay.drain()).isEqualTo(5);
        bus.deliverAll();
        assertThat(order).containsExactly("0", "1", "2", "3", "4");
        assertThat(count("SELECT count(*) FROM event_outbox WHERE published_at IS NULL")).isZero();
        assertThat(relay.drain()).as("nothing published twice by the relay itself").isZero();
    }

    @Test
    void whileTheBrokerIsDownEventsWaitInTheOutboxThenFlow() {
        tx.executeWithoutResult(s -> outbox.add("T", 1, "org-a", Map.of()));
        tx.executeWithoutResult(s -> outbox.add("T", 1, "org-a", Map.of()));
        bus.setDown(true);
        assertThat(relay.drain()).isZero();
        assertThat(relay.relayOnce().failed()).isEqualTo(1);
        assertThat(relay.waiting()).isEqualTo(2);
        assertThat(jdbc.sql("SELECT last_error FROM event_outbox WHERE attempts > 0 ORDER BY created_at LIMIT 1").query(String.class).single())
                .contains("broker down");
        bus.setDown(false);
        assertThat(relay.drain()).isEqualTo(2);
        assertThat(relay.waiting()).isZero();
    }

    @Test
    void aDuplicateDeliveryChangesNothing() {
        bus.subscribe(new MessageBus.Subscription("q", Set.of("T"), "q", processed.once("q", recordEffect()), null));
        tx.executeWithoutResult(s -> outbox.add("T", 1, "org-a", Map.of()));
        relay.drain();
        EventEnvelope sent = bus.published().get(0);
        bus.redeliver(sent);
        bus.redeliver(sent);
        bus.deliverAll();
        assertThat(count("SELECT count(*) FROM effect")).isEqualTo(1);
        assertThat(processed.processed("q", sent.id())).isTrue();
    }

    @Test
    void aConsumerThatCrashesBeforeAcknowledgingProcessesTheEventOnceAfterRestart() {
        bus.subscribe(new MessageBus.Subscription("q", Set.of("T"), "q", processed.once("q", recordEffect()), null));
        bus.crashAfterHandling("q", 1);
        tx.executeWithoutResult(s -> outbox.add("T", 1, "org-a", Map.of()));
        relay.drain();
        assertThat(bus.deliverAll()).as("delivered again after the crash").isEqualTo(2);
        assertThat(count("SELECT count(*) FROM effect")).isEqualTo(1);
    }

    @Test
    void aFailureRollsBackItsEffectsTheRetryProcessesOnce() {
        AtomicInteger calls = new AtomicInteger();
        bus.subscribe(new MessageBus.Subscription("q", Set.of("T"), "q", processed.once("q", (e, d) -> {
            jdbc.sql("INSERT INTO effect (event_id) VALUES (?)").param(e.id()).update();
            if (calls.incrementAndGet() == 1) {
                throw new IllegalStateException("crashed half way");
            }
        }), null));
        tx.executeWithoutResult(s -> outbox.add("T", 1, "org-a", Map.of()));
        relay.drain();
        bus.deliverAll();
        assertThat(calls.get()).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM effect")).as("the first, failed attempt left nothing").isEqualTo(1);
        assertThat(bus.deadLetters()).isEmpty();
    }

    @Test
    void afterTheLastAttemptTheEventIsDeadLetteredAndNotMarkedProcessed() {
        bus.subscribe(new MessageBus.Subscription("q", Set.of("T"), "q", processed.once("q", (e, d) -> {
            throw new IllegalStateException("always");
        }), new MessageBus.RetryPolicy(4, Duration.ofMillis(1), 1, Duration.ofMillis(1))));
        tx.executeWithoutResult(s -> outbox.add("T", 1, "org-a", Map.of()));
        relay.drain();
        bus.deliverAll();
        assertThat(bus.deadLetters()).singleElement().satisfies(d -> assertThat(d.attempts()).isEqualTo(4));
        assertThat(count("SELECT count(*) FROM processed_event")).isZero();
    }

    @Test
    void publishedEventsAreForgottenAfterTheRetention() {
        tx.executeWithoutResult(s -> outbox.add("T", 1, "org-a", Map.of("recipient", "client@example.test")));
        relay.drain();
        Clock later = Clock.offset(clock, Duration.ofDays(2));
        OutboxRelay tomorrow = new OutboxRelay(jdbc, tx, bus, new EventCodec(), later, OutboxRelay.Scope.NONE, 10, Duration.ofDays(1));
        assertThat(tomorrow.relayOnce().deleted()).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM event_outbox")).isZero();
    }
}
