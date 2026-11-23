package ma.ensa.tiko.messaging;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener;
import org.springframework.context.SmartLifecycle;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The message bus over RabbitMQ.
 * <ul>
 *     <li>Events go to the durable topic exchange {@value #EXCHANGE}, routing key = event type,
 *     persistent, with publisher confirms: publish returns only once the broker has the event,
 *     otherwise it throws and the outbox keeps the event.</li>
 *     <li>Each consumer has its durable queue Q bound to its event types, Q.retry (a failed event
 *     waits there for its delay, then goes back to Q) and Q.dlq (after the last attempt).</li>
 *     <li>Acknowledgement is manual and comes after the handler: a consumer that dies before it
 *     is delivered the event again (and recognizes it, see {@link ProcessedEvents}).</li>
 * </ul>
 * Declarations are made again on every (re)connection: the broker can start after the service.
 */
public class RabbitMessageBus implements MessageBus, SmartLifecycle {

    public static final String EXCHANGE = "tiko.events";
    static final String ATTEMPT = "x-tiko-attempt";
    static final String ERROR = "x-tiko-error";
    private static final Logger log = LoggerFactory.getLogger(RabbitMessageBus.class);

    private final ConnectionFactory connections;
    private final RabbitTemplate template;
    private final RabbitAdmin admin;
    private final EventCodec codec;
    private final List<SimpleMessageListenerContainer> containers = new CopyOnWriteArrayList<>();
    private final TopicExchange exchange = new TopicExchange(EXCHANGE, true, false);
    private final List<org.springframework.amqp.core.Declarable> declarables = new CopyOnWriteArrayList<>();
    private volatile boolean running;
    private final ThreadLocal<Boolean> declaring = ThreadLocal.withInitial(() -> false);

    public RabbitMessageBus(ConnectionFactory connections, EventCodec codec) {
        this.connections = connections;
        this.codec = codec;
        if (connections instanceof org.springframework.amqp.rabbit.connection.CachingConnectionFactory caching) {
            // publish returns only once the broker confirmed it has the event
            caching.setPublisherConfirmType(org.springframework.amqp.rabbit.connection.CachingConnectionFactory.ConfirmType.SIMPLE);
        }
        this.template = new RabbitTemplate(connections);
        this.admin = new RabbitAdmin(connections);
        this.admin.setIgnoreDeclarationExceptions(true);
        declarables.add(exchange);
        // the broker may start after the service, or restart: declare everything on every new connection
        connections.addConnectionListener(connection -> declareAll());
    }

    private void declareAll() {
        if (declaring.get()) {
            return;
        }
        declaring.set(true);
        try {
            for (org.springframework.amqp.core.Declarable d : declarables) {
                if (d instanceof TopicExchange e) {
                    admin.declareExchange(e);
                } else if (d instanceof Queue q) {
                    admin.declareQueue(q);
                } else if (d instanceof Binding b) {
                    admin.declareBinding(b);
                }
            }
        } catch (AmqpException e) {
            log.warn("RabbitMQ declarations not made yet: {}", e.getMessage());
        } finally {
            declaring.set(false);
        }
    }

    @Override
    public void publish(EventEnvelope event) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setMessageId(event.id().toString());
        properties.setType(event.type());
        properties.setDeliveryMode(org.springframework.amqp.core.MessageDeliveryMode.PERSISTENT);
        Message message = new Message(codec.encode(event), properties);
        try {
            template.invoke(ops -> {
                ops.send(EXCHANGE, event.type(), message);
                ops.waitForConfirmsOrDie(10_000);
                return null;
            });
        } catch (AmqpException | IllegalStateException e) {
            throw new BrokerUnavailableException("RabbitMQ did not take " + event.type() + ": " + e.getMessage(), e);
        }
    }

    @Override
    public void subscribe(Subscription subscription) {
        String q = subscription.queue();
        Queue queue = QueueBuilder.durable(q).build();
        // a failed event waits in Q.retry for its delay (per-message expiration), then goes back to Q
        Queue retry = QueueBuilder.durable(q + ".retry").deadLetterExchange("").deadLetterRoutingKey(q).build();
        Queue dead = QueueBuilder.durable(q + ".dlq").build();
        declarables.add(queue);
        declarables.add(retry);
        declarables.add(dead);
        for (String type : subscription.types()) {
            declarables.add(BindingBuilder.bind(queue).to(exchange).with(type));
        }
        declareAll();
        SimpleMessageListenerContainer container = new SimpleMessageListenerContainer(connections);
        container.setQueueNames(q);
        container.setAcknowledgeMode(AcknowledgeMode.MANUAL);
        container.setPrefetchCount(10);
        container.setMissingQueuesFatal(false);
        container.setAmqpAdmin(admin);
        container.setMessageListener((ChannelAwareMessageListener) (message, channel) -> onMessage(subscription, message, channel));
        containers.add(container);
        if (running) {
            container.start();
        }
    }

    private void onMessage(Subscription s, Message message, Channel channel) throws Exception {
        long tag = message.getMessageProperties().getDeliveryTag();
        Object header = message.getMessageProperties().getHeaders().get(ATTEMPT);
        int attempt = header instanceof Number n ? n.intValue() : 1;
        EventEnvelope event;
        try {
            event = codec.decode(message.getBody());
        } catch (RuntimeException e) {
            // not an event at all: straight to the dead-letter queue, never retried
            sendRaw(channel, "", s.queue() + ".dlq", message.getBody(), attempt, "not an event: " + e.getMessage(), null);
            channel.basicAck(tag, false);
            return;
        }
        try {
            s.handler().handle(event, new Delivery(attempt, s.retry().maxAttempts()));
            channel.basicAck(tag, false);
        } catch (Exception e) {
            String error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            try {
                if (attempt < s.retry().maxAttempts()) {
                    long delay = s.retry().delayBefore(attempt + 1).toMillis();
                    sendRaw(channel, "", s.queue() + ".retry", message.getBody(), attempt + 1, error, String.valueOf(delay));
                    log.warn("{}: {} {} failed (attempt {}/{}), retried in {} ms: {}", s.queue(), event.type(), event.id(), attempt,
                            s.retry().maxAttempts(), delay, error);
                } else {
                    sendRaw(channel, "", s.queue() + ".dlq", message.getBody(), attempt, error, null);
                    log.error("{}: {} {} failed {} time(s), moved to {}.dlq: {}", s.queue(), event.type(), event.id(), attempt, s.queue(), error);
                }
                channel.basicAck(tag, false);
            } catch (Exception republish) {
                // could not park it: leave it to the broker, it comes back
                channel.basicNack(tag, false, true);
            }
        }
    }

    private static void sendRaw(Channel channel, String exchange, String routingKey, byte[] body, int attempt, String error, String expiration)
            throws java.io.IOException {
        Map<String, Object> headers = new HashMap<>();
        headers.put(ATTEMPT, attempt);
        headers.put(ERROR, error.length() > 500 ? error.substring(0, 500) : error);
        AMQP.BasicProperties.Builder props = new AMQP.BasicProperties.Builder()
                .contentType("application/json").deliveryMode(2).headers(headers);
        if (expiration != null) {
            props.expiration(expiration);
        }
        channel.basicPublish(exchange, routingKey, props.build(), body);
    }

    /** For docs and tests: how many messages wait in a queue (-1 when the broker cannot say). */
    public long count(String queue) {
        try {
            java.util.Properties info = admin.getQueueProperties(queue);
            return info == null ? -1 : ((Number) info.get(RabbitAdmin.QUEUE_MESSAGE_COUNT)).longValue();
        } catch (AmqpException e) {
            return -1;
        }
    }

    @Override
    public void start() {
        running = true;
        containers.forEach(SimpleMessageListenerContainer::start);
    }

    @Override
    public void stop() {
        running = false;
        containers.forEach(SimpleMessageListenerContainer::stop);
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    static String text(byte[] body) {
        return new String(body, StandardCharsets.UTF_8);
    }
}
