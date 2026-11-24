package ma.ensa.platformservice;

import com.jayway.jsonpath.JsonPath;
import ma.ensa.platformservice.billing.Purge;
import ma.ensa.tiko.messaging.EventTypes;
import ma.ensa.tiko.messaging.InMemoryMessageBus;
import ma.ensa.tiko.messaging.OutboxRelay;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Step 3.7: the purge of an organization created by a REAL signup (e-mail verification, signup
 * session, verification e-mail): everything personal goes, accounting and the audit log stay. The
 * real-stack run found that such an organization could not be purged (V10).
 */
class PurgeTest extends PlatformIntegrationTest {

    @Autowired
    Purge purge;
    @Autowired
    InMemoryMessageBus bus;
    @Autowired
    OutboxRelay relay;
    @Autowired
    PlatformTransactionManager transactions;

    static long count(String table, UUID org) throws Exception {
        String column = table.equals("organization") ? "id" : "organization_id";
        return SignupTest.count("SELECT count(*) FROM " + table + " WHERE " + column + " = ?", org);
    }

    @Test
    void anOrganizationCreatedByARealSignupIsPurgedAndOnlyAccountingAndAuditStay() throws Exception {
        String email = "purge." + System.nanoTime() + "@example.com";
        String created = mvc.perform(post("/api/platform/signup").contentType(MediaType.APPLICATION_JSON).content(SignupTest.body(email)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID org = UUID.fromString(JsonPath.read(created, "$.organizationId"));
        bus.pump(relay);
        assertThat(count("email_verification", org)).isEqualTo(1);
        assertThat(count("signup_session", org)).isEqualTo(1);
        assertThat(count("email_outbox", org)).isEqualTo(1);
        String subject = String.valueOf(SignupTest.single("SELECT user_subject FROM membership WHERE organization_id = ?", org));

        new TransactionTemplate(transactions).executeWithoutResult(s -> purge.organization(org));

        // gone: people, their secrets, the e-mails, the sites, the account
        for (String table : new String[]{"membership", "membership_site", "email_verification", "signup_session", "email_outbox", "notification_log", "site"}) {
            assertThat(count(table, org)).as(table).isZero();
        }
        assertThat(identity.deleted).contains(subject);
        assertThat(SignupTest.single("SELECT name FROM organization WHERE id = ?", org)).isEqualTo("Organisation supprimée");
        // kept: the organization row (renamed), billing for accounting, the audit log
        assertThat(count("organization", org)).isEqualTo(1);
        assertThat(count("subscription", org)).isEqualTo(1);
        assertThat(count("invoice", org)).isEqualTo(1);
        assertThat(SignupTest.count("SELECT count(*) FROM audit_log WHERE organization_id = ? AND code IN ('ORG_CREATED', 'ORG_PURGED')", org)).isEqualTo(2);
        // the other services are asked through the broker
        bus.pump(relay);
        assertThat(bus.published(EventTypes.ORGANIZATION_PURGE_REQUESTED)).anySatisfy(e -> assertThat(e.organizationId()).isEqualTo(org.toString()));
        // the published events of the organization (one held the admin's address in the verification e-mail) are gone
        assertThat(SignupTest.count("SELECT count(*) FROM event_outbox WHERE organization_id = ? AND type = 'EmailQueued'", org.toString())).isZero();
    }
}
