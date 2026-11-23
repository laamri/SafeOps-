package ma.ensa.queueservice.messaging;

import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantDatabase;
import ma.ensa.tiko.messaging.EventEnvelope;
import ma.ensa.tiko.messaging.EventTypes;
import ma.ensa.tiko.messaging.MessageBus;
import ma.ensa.tiko.messaging.Outbox;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The purge of a cancelled organization, asked by platform-service through the broker
 * (OrganizationPurgeRequested, queue queue.purge), once per event. Row-level security lets the PURGE
 * context reach that organization only. Done, it answers OrganizationPurged with what it deleted
 * (counts only), which platform-service writes to the organization's audit log. If this service is
 * down when the purge is asked, the request waits in its queue.
 */
@Configuration(proxyBeanMethods = false)
public class PurgeConsumer {

    public static final String QUEUE = "queue.purge";

    private final JdbcTemplate jdbc;
    private final TenantDatabase tenants;
    private final Outbox outbox;

    public PurgeConsumer(JdbcTemplate jdbc, TenantDatabase tenants, Outbox outbox) {
        this.jdbc = jdbc;
        this.tenants = tenants;
        this.outbox = outbox;
    }

    void purge(EventEnvelope event, MessageBus.Delivery delivery) {
        String organization = event.organizationId();
        if (organization.isBlank()) {
            return;
        }
        TenantContext purge = new TenantContext("platform-service", "", organization, "", "PURGE", List.of(), false);
        Map<String, Object> deleted = tenants.as(purge, "", () -> {
            Map<String, Object> counts = new LinkedHashMap<>();
            counts.put("tickets", jdbc.update("DELETE FROM ticket WHERE organization_id = ?", organization));
            jdbc.update("DELETE FROM weekly_hours WHERE organization_id = ?", organization);
            counts.put("queues", jdbc.update("DELETE FROM service_queue WHERE organization_id = ?", organization));
            jdbc.update("DELETE FROM establishment WHERE organization_id = ?", organization);
            // this organization's events already published (a customer e-mail request holds an address)
            jdbc.update("DELETE FROM event_outbox WHERE organization_id = ? AND published_at IS NOT NULL", organization);
            return counts;
        });
        outbox.add(EventTypes.ORGANIZATION_PURGED, 1, organization, Map.of("service", "queue-service", "deleted", deleted));
    }

    @Bean
    MessageBus.Subscription purgeSubscription() {
        return new MessageBus.Subscription(QUEUE, Set.of(EventTypes.ORGANIZATION_PURGE_REQUESTED), QUEUE, this::purge, null);
    }
}
