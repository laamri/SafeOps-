package ma.ensa.platformservice.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.ZoneId;

@Configuration
@EnableConfigurationProperties(PlatformProperties.class)
public class PlatformConfiguration {

    /** Tiko's single "today": the date in Africa/Casablanca. Tests replace this bean. */
    public static final ZoneId ZONE = ZoneId.of("Africa/Casablanca");

    @Bean
    Clock clock() {
        return Clock.system(ZONE);
    }
}
