package ma.ensa.notification;

import ma.ensa.tiko.context.EmailNoticeMessage;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Queue;
import org.springframework.boot.builder.SpringApplicationBuilder;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationApplicationTest {
    @Test
    void workerStartsAndDeclaresDurableMailAndFailedMailQueues() {
        try (var context = new SpringApplicationBuilder(NotificationApplication.class).run(
                "--server.port=0",
                "--spring.rabbitmq.listener.simple.auto-startup=false",
                "--spring.rabbitmq.dynamic=false",
                "--spring.rabbitmq.password=test",
                "--tiko.context.key=notification-integration-test-local-key")) {
            var queues = context.getBeansOfType(Queue.class).values();
            assertThat(queues).hasSize(2).allMatch(Queue::isDurable);
            Queue email = queues.stream().filter(queue -> queue.getName().equals(EmailNoticeMessage.QUEUE))
                    .findFirst().orElseThrow();
            assertThat(email.getArguments()).containsEntry("x-dead-letter-routing-key", EmailNoticeMessage.DEAD_LETTER_QUEUE);
            assertThat(queues).extracting(Queue::getName).contains(EmailNoticeMessage.DEAD_LETTER_QUEUE);
        }
    }
}
