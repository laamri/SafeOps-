package ma.ensa.appointmentservice.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** The hourly reminder job. Off in tests, which run it for a chosen instant. */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "appointment.reminders.scheduler-enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfiguration {
}
