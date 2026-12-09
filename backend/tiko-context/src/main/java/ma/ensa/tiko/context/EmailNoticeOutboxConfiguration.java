package ma.ensa.tiko.context;

import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@AutoConfiguration
@ConditionalOnClass(RabbitTemplate.class)
@ConditionalOnProperty(name = "tiko.notifications.rabbit-enabled", havingValue = "true")
@EnableScheduling
public class EmailNoticeOutboxConfiguration {
    @Bean
    EmailNoticeOutbox emailNoticeOutbox(JdbcClient jdbc, RabbitTemplate rabbit, PlatformTransactionManager transactions) {
        return new EmailNoticeOutbox(jdbc, rabbit, new TransactionTemplate(transactions));
    }
}
