package ma.ensa.appointmentservice.config;

import ma.ensa.appointmentservice.booking.QueueDirectory;
import ma.ensa.tiko.context.ContextSigner;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Public booking resolves a QR code's public code through queue-service (tiko.queue.url). */
@Configuration
public class BookingConfiguration {

    @Bean
    @ConditionalOnMissingBean(QueueDirectory.class)
    QueueDirectory queueDirectory(ContextSigner signer, @Value("${tiko.queue.url:http://localhost:8081}") String queueUrl) {
        return new QueueDirectory.Http(signer, queueUrl);
    }
}
