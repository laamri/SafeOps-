package ma.ensa.platformservice;

import ma.ensa.platformservice.billing.BillingFixture;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantDatabase;
import ma.ensa.tiko.messaging.InMemoryMessageBus;
import ma.ensa.tiko.messaging.Outbox;
import ma.ensa.tiko.messaging.OutboxRelay;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Step 3.2: the outbox in platform-service, under row-level security. Any caller adds events in its
 * own transaction; nobody but the outbox relay reads them (an event of another organization, or an
 * e-mail address in an e-mail request, is never visible to a member); the relay publishes them.
 */
class MessagingWiringTest extends PlatformIntegrationTest {

    @Autowired
    Outbox outbox;
    @Autowired
    OutboxRelay relay;
    @Autowired
    InMemoryMessageBus bus;
    @Autowired
    TenantDatabase tenants;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    PlatformTransactionManager transactions;

    @BeforeEach
    void clean() throws Exception {
        relay.drain();
        bus.reset();
    }

    @Test
    void aMemberAddsEventsButReadsNoneOnlyTheRelayDoes() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        TenantContext member = new TenantContext(org.youSubject, "", org.id.toString(), "ACTIVE", "ORG_ADMIN", List.of(), false);
        TransactionTemplate tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(s -> tenants.as(member, "", () -> outbox.add("AuditRecorded", 1, org.id.toString(), Map.of("code", "X"))));
        long seen = tx.execute(s -> tenants.as(member, "", () -> jdbc.sql("SELECT count(*) FROM event_outbox").query(Long.class).single()));
        assertThat(seen).as("row-level security: a member reads no event").isZero();
        assertThat(org.count("SELECT count(*) FROM event_outbox WHERE organization_id = :org::text")).isEqualTo(1);
        assertThat(relay.drain()).isEqualTo(1);
        assertThat(bus.published("AuditRecorded")).singleElement().satisfies(e -> assertThat(e.organizationId()).isEqualTo(org.id.toString()));
        assertThat(org.count("SELECT count(*) FROM event_outbox WHERE organization_id = :org::text AND published_at IS NOT NULL")).isEqualTo(1);
    }
}
