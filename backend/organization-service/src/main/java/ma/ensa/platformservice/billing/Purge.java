package ma.ensa.platformservice.billing;

import ma.ensa.platformservice.identity.IdentityProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Purge of a cancelled organization, platform.billing.purge-days after the cancellation (90 by
 * default). Deleted: sites, memberships and their site assignments, signup and verification
 * secrets, e-mails, billing notices, and the user accounts that belong to no other organization.
 * Kept for accounting: the organization row (name replaced), subscription, invoices, payments,
 * status history and audit log. The other services' data is purged through {@link ServicePurge}.
 */
@Component
public class Purge {

    /** Another service's data of an organization (queue-service, appointment-service). */
    public interface ServicePurge {
        void purge(UUID organizationId);
    }

    private final JdbcClient jdbc;
    private final Platform platform;
    private final IdentityProvider identity;
    private final List<ServicePurge> services;
    private final Clock clock;

    public Purge(JdbcClient jdbc, Platform platform, IdentityProvider identity, List<ServicePurge> services, Clock clock) {
        this.jdbc = jdbc;
        this.platform = platform;
        this.identity = identity;
        this.services = services;
        this.clock = clock;
    }

    public void organization(UUID id) {
        platform.run(() -> {
            for (ServicePurge service : services) {
                service.purge(id);
            }
            List<String> subjects = jdbc.sql("""
                            SELECT m.user_subject FROM membership m WHERE m.organization_id = ?
                            AND NOT EXISTS (SELECT 1 FROM membership o WHERE o.user_subject = m.user_subject AND o.organization_id <> m.organization_id)""")
                    .param(id).query(String.class).list();
            // written out per table: nothing but bound parameters is ever added to a query
            for (String delete : List.of(
                    "DELETE FROM membership_site WHERE organization_id = ?",
                    "DELETE FROM email_verification WHERE organization_id = ?",
                    "DELETE FROM signup_session WHERE organization_id = ?",
                    "DELETE FROM email_outbox WHERE organization_id = ?",
                    "DELETE FROM notification_log WHERE organization_id = ?")) {
                jdbc.sql(delete).param(id).update();
            }
            jdbc.sql("DELETE FROM membership WHERE organization_id = ?").param(id).update();
            jdbc.sql("DELETE FROM site WHERE organization_id = ?").param(id).update();
            jdbc.sql("UPDATE organization SET name = 'Organisation supprimée' WHERE id = ?").param(id).update();
            jdbc.sql("UPDATE subscription SET purged_at = ? WHERE organization_id = ?").params(OffsetDateTime.now(clock), id).update();
            platform.audit(id, DailyJob.ACTOR, "ORG_PURGED", subjects.size() + " account(s)");
            // the accounts go once the purge is committed (an account deleted for a purge rolled back cannot come back)
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        subjects.forEach(identity::deleteUserQuietly);
                    }
                });
            } else {
                subjects.forEach(identity::deleteUserQuietly);
            }
        });
    }
}
