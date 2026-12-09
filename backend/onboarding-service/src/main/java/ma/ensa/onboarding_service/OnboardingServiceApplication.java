package ma.ensa.onboarding_service;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class OnboardingServiceApplication {
    public static void main(String[] args) {
        if (args.length == 2 && "provision-database".equals(args[0])) {
            ma.ensa.onboarding_service.database.TenantDatabaseProvisioner.run(java.util.UUID.fromString(args[1]));
            return;
        }
        SpringApplication.run(OnboardingServiceApplication.class, args);
    }
}
