package ma.ensa.platformservice;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * The platform: organizations (the paying clients), their sites, and the memberships that say
 * which user belongs to which organization, with which role, on which sites.
 * It is the source of truth the api-gateway asks for every authenticated request.
 */
@SpringBootApplication
public class PlatformServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(PlatformServiceApplication.class, args);
    }
}
