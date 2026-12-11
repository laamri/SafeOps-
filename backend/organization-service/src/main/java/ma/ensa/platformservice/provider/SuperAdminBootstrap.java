package ma.ensa.platformservice.provider;

import ma.ensa.platformservice.billing.Platform;
import ma.ensa.platformservice.identity.IdentityProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Locale;

/**
 * Creates the FIRST SUPER_ADMIN, once, from environment variables. There is no default password:
 * SUPER_ADMIN_EMAIL and SUPER_ADMIN_PASSWORD must be set by whoever runs the command
 * (scripts/create-super-admin.ps1 or .sh), and the password goes to Keycloak only.
 * When a SUPER_ADMIN already exists, nothing is created.
 */
@Service
public class SuperAdminBootstrap {

    public enum Outcome { CREATED, ALREADY_EXISTS, MISSING_VALUES }

    private final JdbcClient jdbc;
    private final Platform platform;
    private final IdentityProvider identity;
    private final Clock clock;

    public SuperAdminBootstrap(JdbcClient jdbc, Platform platform, IdentityProvider identity, Clock clock) {
        this.jdbc = jdbc;
        this.platform = platform;
        this.identity = identity;
        this.clock = clock;
    }

    public Outcome create(String email, String name, String password) {
        if (email == null || email.isBlank() || password == null || password.length() < 12) {
            return Outcome.MISSING_VALUES;
        }
        return platform.run(() -> {
            // one-time: the lock makes two concurrent runs create one admin at most
            jdbc.sql("LOCK TABLE platform_staff IN EXCLUSIVE MODE").update();
            if (jdbc.sql("SELECT count(*) FROM platform_staff WHERE role = 'SUPER_ADMIN'").query(Long.class).single() > 0) {
                return Outcome.ALREADY_EXISTS;
            }
            String address = email.trim().toLowerCase(Locale.ROOT);
            String displayName = name == null || name.isBlank() ? "Super Admin" : name.trim();
            String subject = identity.createUser(address, displayName, password);
            try {
                identity.markEmailVerified(subject);
                jdbc.sql("INSERT INTO platform_staff (subject, email, display_name, role, created_at) VALUES (?, ?, ?, 'SUPER_ADMIN', ?)")
                        .params(subject, address, displayName, OffsetDateTime.now(clock)).update();
                platform.audit(null, "bootstrap", "SUPER_ADMIN_CREATED", address);
                return Outcome.CREATED;
            } catch (RuntimeException e) {
                identity.deleteUserQuietly(subject);
                throw e;
            }
        });
    }

    /**
     * {@code java -jar app.jar --platform.bootstrap.super-admin=true --spring.main.web-application-type=none}:
     * runs the creation and exits (0 created, 3 already exists, 2 missing values).
     */
    @Component
    @ConditionalOnProperty(name = "platform.bootstrap.super-admin", havingValue = "true")
    static class Command implements ApplicationRunner {

        private static final Logger log = LoggerFactory.getLogger(Command.class);

        private final SuperAdminBootstrap bootstrap;
        private final Environment environment;
        private final ApplicationContext context;
        private final org.springframework.transaction.support.TransactionTemplate tx;

        Command(SuperAdminBootstrap bootstrap, Environment environment, ApplicationContext context,
                org.springframework.transaction.support.TransactionTemplate tx) {
            this.bootstrap = bootstrap;
            this.environment = environment;
            this.context = context;
            this.tx = tx;
        }

        @Override
        public void run(ApplicationArguments args) {
            Outcome outcome = tx.execute(status -> bootstrap.create(environment.getProperty("SUPER_ADMIN_EMAIL"),
                    environment.getProperty("SUPER_ADMIN_NAME"), environment.getProperty("SUPER_ADMIN_PASSWORD")));
            // the outcome only, never the password
            switch (outcome) {
                case CREATED -> log.info("SUPER_ADMIN created");
                case ALREADY_EXISTS -> log.warn("a SUPER_ADMIN already exists: nothing created");
                case MISSING_VALUES -> log.error("set SUPER_ADMIN_EMAIL and SUPER_ADMIN_PASSWORD (12+ characters); there is no default");
                case null -> log.error("no outcome");
            }
            int code = outcome == Outcome.CREATED ? 0 : outcome == Outcome.ALREADY_EXISTS ? 3 : 2;
            System.exit(SpringApplication.exit(context, () -> code));
        }
    }
}
