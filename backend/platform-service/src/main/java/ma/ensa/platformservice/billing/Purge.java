package ma.ensa.platformservice.billing;

import ma.ensa.tiko.messaging.EventTypes;
import ma.ensa.tiko.messaging.Outbox;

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
 * status history and audit log. The other services' data: an OrganizationPurgeRequested event,
 * written in the purge's transaction; queue- and appointment-service purge and confirm with
 * OrganizationPurged (in the organization's audit log). They do it even if they were down at the
 * time: the event waits for them in their queue.
 */
@Component
public class Purge {

    private final JdbcClient jdbc;
    private final Platform platform;
    private final IdentityProvider identity;
    private final Outbox outbox;
    private final Clock clock;

    public Purge(JdbcClient jdbc, Platform platform, IdentityProvider identity, Outbox outbox, Clock clock) {
        this.jdbc = jdbc;
        this.platform = platform;
        this.identity = identity;
        this.outbox = outbox;
        this.clock = clock;
    }

    public void organization(UUID id) {
        platform.run(() -> {
            outbox.add(EventTypes.ORGANIZATION_PURGE_REQUESTED, 1, id.toString(), java.util.Map.of());
            List<String> subjects = jdbc.sql("""
                            SELECT m.user_subject FROM membership m WHERE m.organization_id = ?
                            AND NOT EXISTS (SELECT 1 FROM membership o WHERE o.user_subject = m.user_subject AND o.organization_id <> m.organization_id)""")
                    .param(id).query(String.class).list();
            for (String table : List.of("membership_site", "email_verification", "signup_session", "email_outbox", "notification_log")) {
                jdbc.sql("DELETE FROM " + table + " WHERE organization_id = ?").param(id).update();
            }
            jdbc.sql("DELETE FROM membership WHERE organization_id = ?").param(id).update();
            jdbc.sql("DELETE FROM site WHERE organization_id = ?").param(id).update();
            // events of this organization already published (an e-mail request holds an address)
            jdbc.sql("DELETE FROM event_outbox WHERE organization_id = ? AND published_at IS NOT NULL").param(id.toString()).update();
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
