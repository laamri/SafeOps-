package ma.ensa.queueservice.domain;

import ma.ensa.tiko.context.QueueChanged;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
@ConditionalOnProperty(name = "tiko.notifications.rabbit-enabled", havingValue = "true")
class QueueChangeRelay {
    private final JdbcClient jdbc;
    private final RabbitTemplate rabbit;
    private final TransactionTemplate transaction;
    private final JsonMapper json = JsonMapper.builder().build();

    QueueChangeRelay(JdbcClient jdbc, RabbitTemplate rabbit, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.rabbit = rabbit;
        this.transaction = new TransactionTemplate(transactionManager);
        this.rabbit.setMandatory(true);
    }

    @Scheduled(fixedDelayString = "${tiko.queue.events.poll-ms:1000}")
    void relay() {
        try {
            // the outbox is under forced row-level security: only the relay role reads and removes rows
            for (int sent = 0; sent < 50 && Boolean.TRUE.equals(ma.ensa.tiko.context.TenantContextHolder.runAs(
                    ma.ensa.tiko.context.OutboxRelay.CONTEXT, "", () -> transaction.execute(status -> publishOne()))); sent++) {
                // Commit each confirmed message independently.
            }
        } catch (RuntimeException failure) {
            LoggerFactory.getLogger(getClass()).warn("Queue event outbox will retry: {}", failure.getClass().getSimpleName());
        }
    }

    private boolean publishOne() {
        var pending = jdbc.sql("""
                SELECT id, organization_id, queue_id, ticket_id FROM queue_change_outbox
                ORDER BY created_at, id LIMIT 1 FOR UPDATE SKIP LOCKED
                """).query((rs, row) -> new QueueChanged(1, rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getObject(3, Long.class), rs.getObject(4, UUID.class))).optional();
        if (pending.isEmpty()) return false;
        var event = pending.get();
        var id = event.id().toString();
        var message = MessageBuilder.withBody(json.writeValueAsBytes(event)).setMessageId(id)
                .setContentType(MessageProperties.CONTENT_TYPE_JSON).setDeliveryMode(MessageDeliveryMode.PERSISTENT).build();
        var confirmation = new CorrelationData(id);
        rabbit.send(QueueChanged.EXCHANGE, QueueChanged.KEY, message, confirmation);
        try {
            if (!confirmation.getFuture().get(5, TimeUnit.SECONDS).isAck() || confirmation.getReturned() != null) {
                throw new IllegalStateException("Queue event not routed");
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(failure);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException failure) {
            throw new IllegalStateException(failure);
        }
        jdbc.sql("DELETE FROM queue_change_outbox WHERE id=?").param(event.id()).update();
        return true;
    }
}
