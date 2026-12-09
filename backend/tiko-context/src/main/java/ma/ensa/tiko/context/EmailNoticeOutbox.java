package ma.ensa.tiko.context;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

class EmailNoticeOutbox {
    private static final Logger LOG = LoggerFactory.getLogger(EmailNoticeOutbox.class);
    private final JdbcClient jdbc;
    private final RabbitTemplate rabbit;
    private final TransactionTemplate transactions;
    private final JsonMapper json = JsonMapper.builder().build();

    EmailNoticeOutbox(JdbcClient jdbc, RabbitTemplate rabbit, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.rabbit = rabbit;
        this.transactions = transactions;
        this.rabbit.setMandatory(true);
    }

    @EventListener
    public void enqueue(OrganizationEmailNotice notice) {
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Email notice must be recorded inside the business transaction");
        }
        jdbc.sql("""
                INSERT INTO email_notice_outbox (id, organization_id, recipient, subject, body)
                VALUES (?, ?, ?, ?, ?)
                """).params(UUID.randomUUID(), notice.organizationId(), notice.recipient(), notice.subject(), notice.body())
                .update();
    }

    @Scheduled(fixedDelayString = "${tiko.notifications.poll-delay:2000}")
    public void publishPending() {
        try {
            // the outbox is under forced row-level security: only the relay role reads and removes rows
            for (int i = 0; i < 25 && Boolean.TRUE.equals(TenantContextHolder.runAs(OutboxRelay.CONTEXT, "",
                    () -> transactions.execute(status -> publishNext()))); i++) {
                // Each confirmed message commits individually.
            }
        } catch (RuntimeException failure) {
            LOG.warn("Email outbox publish will retry: {}", failure.getClass().getSimpleName());
        }
    }

    private boolean publishNext() {
        var pending = jdbc.sql("""
                SELECT id, organization_id, recipient, subject, body FROM email_notice_outbox
                ORDER BY created_at, id LIMIT 1 FOR UPDATE SKIP LOCKED
                """).query((rs, row) -> new EmailNoticeMessage(rs.getObject("id", UUID.class),
                        rs.getString("organization_id"), rs.getString("recipient"), rs.getString("subject"),
                        rs.getString("body"))).optional();
        if (pending.isEmpty()) return false;
        EmailNoticeMessage notice = pending.get();
        var message = MessageBuilder.withBody(json.writeValueAsBytes(notice))
                .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                .setMessageId(notice.id().toString()).build();
        var correlation = new CorrelationData(notice.id().toString());
        rabbit.send("", EmailNoticeMessage.QUEUE, message, correlation);
        try {
            if (!correlation.getFuture().get(5, TimeUnit.SECONDS).isAck() || correlation.getReturned() != null) {
                throw new IllegalStateException("RabbitMQ did not accept the notification");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Email outbox publishing interrupted", e);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException("RabbitMQ publisher confirmation unavailable", e);
        }
        jdbc.sql("DELETE FROM email_notice_outbox WHERE id = ?").param(notice.id()).update();
        return true;
    }
}
