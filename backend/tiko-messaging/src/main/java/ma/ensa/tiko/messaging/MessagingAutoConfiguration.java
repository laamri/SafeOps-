package ma.ensa.tiko.messaging;

import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantDatabase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Messaging for a Tiko service:
 * <ul>
 *     <li>tiko.messaging.broker: "memory" (default: the in-memory fake broker, tests and a single
 *     service alone) or "rabbit" (RabbitMQ, the running stack);</li>
 *     <li>tiko.messaging.relay-enabled (default true) and tiko.messaging.relay-interval (PT1S):
 *     the outbox relay's own thread; tests turn it off and call {@link OutboxRelay#drain()};</li>
 *     <li>tiko.messaging.outbox-retention (P1D): published events are then deleted.</li>
 * </ul>
 * Every {@link MessageBus.Subscription} bean is subscribed at startup, its handler made idempotent
 * by {@link ProcessedEvents}.
 */
@AutoConfiguration(afterName = {"org.springframework.boot.jdbc.autoconfigure.JdbcClientAutoConfiguration",
        "org.springframework.boot.amqp.autoconfigure.RabbitAutoConfiguration",
        "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration",
        "org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration"})
public class MessagingAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(MessagingAutoConfiguration.class);

    /** The outbox relay's database role: only it reads and marks the outbox (row-level security). */
    public static final TenantContext RELAY = new TenantContext("outbox-relay", "", "", "", "OUTBOX_RELAY", List.of(), false);

    private static Clock clock(ObjectProvider<Clock> clock) {
        return clock.getIfAvailable(Clock::systemUTC);
    }

    @Bean
    @ConditionalOnMissingBean
    EventCodec eventCodec() {
        return new EventCodec();
    }

    @Bean
    @ConditionalOnMissingBean(MessageBus.class)
    @ConditionalOnProperty(name = "tiko.messaging.broker", havingValue = "memory", matchIfMissing = true)
    InMemoryMessageBus inMemoryMessageBus() {
        return new InMemoryMessageBus();
    }

    /** RabbitMQ, when tiko.messaging.broker=rabbit (spring.rabbitmq.* from the environment). */
    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    @org.springframework.boot.autoconfigure.condition.ConditionalOnClass(name = "org.springframework.amqp.rabbit.core.RabbitTemplate")
    @ConditionalOnProperty(name = "tiko.messaging.broker", havingValue = "rabbit")
    static class Rabbit {
        @Bean
        @ConditionalOnMissingBean(MessageBus.class)
        RabbitMessageBus rabbitMessageBus(org.springframework.amqp.rabbit.connection.ConnectionFactory connections, EventCodec codec) {
            return new RabbitMessageBus(connections, codec);
        }
    }

    @Bean
    @ConditionalOnMissingBean
    Outbox outbox(JdbcClient jdbc, EventCodec codec, ObjectProvider<Clock> clock) {
        return new Outbox(jdbc, codec, clock(clock));
    }

    /** Customer e-mails of a service: an event to platform-service, never an HTTP call. */
    @Bean
    @ConditionalOnMissingBean(ma.ensa.tiko.context.OrganizationEmails.class)
    ma.ensa.tiko.context.OrganizationEmails organizationEmails(Outbox outbox) {
        return new OutboxOrganizationEmails(outbox);
    }

    @Bean
    @ConditionalOnMissingBean
    AuditTrail auditTrail(Outbox outbox) {
        return new AuditTrail(outbox);
    }

    @Bean
    @ConditionalOnMissingBean
    ProcessedEvents processedEvents(JdbcClient jdbc, PlatformTransactionManager transactions, ObjectProvider<Clock> clock) {
        return new ProcessedEvents(jdbc, new TransactionTemplate(transactions), clock(clock));
    }

    @Bean
    @ConditionalOnMissingBean
    OutboxRelay outboxRelay(JdbcClient jdbc, PlatformTransactionManager transactions, MessageBus bus, EventCodec codec,
                            ObjectProvider<Clock> clock, ObjectProvider<TenantDatabase> tenants,
                            @Value("${tiko.messaging.relay-batch:100}") int batch,
                            @Value("${tiko.messaging.outbox-retention:P1D}") Duration retention) {
        TenantDatabase database = tenants.getIfAvailable();
        OutboxRelay.Scope scope = database == null ? OutboxRelay.Scope.NONE : new OutboxRelay.Scope() {
            @Override
            public <T> T run(Supplier<T> work) {
                return database.as(RELAY, "", work);
            }
        };
        return new OutboxRelay(jdbc, new TransactionTemplate(transactions), bus, codec, clock(clock), scope, batch, retention);
    }

    /** The relay's own thread: one round every relay-interval, whatever the rest of the service does. */
    @Bean
    @ConditionalOnProperty(name = "tiko.messaging.relay-enabled", havingValue = "true", matchIfMissing = true)
    SmartLifecycle outboxRelayThread(OutboxRelay relay, @Value("${tiko.messaging.relay-interval:PT1S}") Duration interval) {
        return new SmartLifecycle() {
            private ScheduledExecutorService executor;

            @Override
            public void start() {
                executor = Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "outbox-relay");
                    t.setDaemon(true);
                    return t;
                });
                executor.scheduleWithFixedDelay(() -> {
                    try {
                        relay.relayOnce();
                    } catch (RuntimeException e) {
                        log.warn("outbox relay round failed: {}", e.getMessage());
                    }
                }, interval.toMillis(), interval.toMillis(), TimeUnit.MILLISECONDS);
            }

            @Override
            public void stop() {
                if (executor != null) {
                    executor.shutdownNow();
                }
            }

            @Override
            public boolean isRunning() {
                return executor != null && !executor.isShutdown();
            }
        };
    }

    /** Subscribes every consumer declared as a bean, once the application is assembled. */
    @Bean
    SmartInitializingSingleton messagingSubscriptions(MessageBus bus, ProcessedEvents processed, ObjectProvider<MessageBus.Subscription> subscriptions) {
        return () -> subscriptions.orderedStream().forEach(s -> {
            bus.subscribe(new MessageBus.Subscription(s.queue(), s.types(), s.consumer(), processed.once(s.consumer(), s.handler()), s.retry()));
            log.info("subscribed {} to {}", s.queue(), s.types());
        });
    }
}
