package ma.ensa.platformservice.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** The nightly billing job (DailyJob). Off in tests, which run the job for a chosen day themselves. */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "platform.billing.scheduler-enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfiguration {
}
