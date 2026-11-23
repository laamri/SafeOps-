package ma.ensa.platformservice.messaging;

import ma.ensa.platformservice.billing.Platform;
import ma.ensa.platformservice.email.EmailSender;
import ma.ensa.tiko.messaging.EventEnvelope;
import ma.ensa.tiko.messaging.EventTypes;
import ma.ensa.tiko.messaging.MessageBus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * What platform-service consumes from the other services (each handler runs once per event, see
 * ProcessedEvents):
 * <ul>
 *     <li>platform.email-requests - EmailRequested: a customer e-mail is stored and queued for delivery;</li>
 *     <li>platform.audit - AuditRecorded: an action of queue- or appointment-service in the
 *     organization's audit log;</li>
 *     <li>platform.purge - OrganizationPurged: a service confirms the purge, written to the audit log.</li>
 * </ul>
 * An event that can never be applied (unknown organization, malformed) is logged and dropped, not
 * retried: retrying would only fill the dead-letter queue with the same answer.
 */
@Configuration(proxyBeanMethods = false)
public class PlatformConsumers {

    public static final String EMAIL_REQUESTS = "platform.email-requests";
    public static final String AUDIT = "platform.audit";
    public static final String PURGE = "platform.purge";

    private static final Logger log = LoggerFactory.getLogger(PlatformConsumers.class);
    static final Pattern CODE = Pattern.compile("[A-Z_]{1,48}");
    static final Pattern EMAIL = Pattern.compile("[^@\\s]{1,64}@[^@\\s]{1,189}\\.[^@\\s.]{2,}");

    private final JdbcClient jdbc;
    private final Platform platform;
    private final EmailSender email;
    private final ma.ensa.platformservice.email.EmailTemplates templates;

    public PlatformConsumers(JdbcClient jdbc, Platform platform, EmailSender email, ma.ensa.platformservice.email.EmailTemplates templates) {
        this.templates = templates;
        this.jdbc = jdbc;
        this.platform = platform;
        this.email = email;
    }

    private UUID organization(EventEnvelope event) {
        try {
            UUID id = UUID.fromString(event.organizationId());
            boolean exists = platform.run(() -> jdbc.sql("SELECT count(*) FROM organization WHERE id = ?").param(id).query(Long.class).single() > 0);
            return exists ? id : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    void emailRequested(EventEnvelope event, MessageBus.Delivery delivery) {
        UUID org = organization(event);
        String recipient = event.text("recipient").trim();
        String template = event.text("template");
        Map<String, String> params = new java.util.HashMap<>();
        if (event.payload().get("params") instanceof Map<?, ?> values) {
            ((Map<String, Object>) values).forEach((k, v) -> params.put(k, v == null ? "" : cut(String.valueOf(v), 500)));
        }
        if (org == null || !EMAIL.matcher(recipient).matches() || recipient.length() > 254 || event.version() != 2
                || !ma.ensa.platformservice.email.EmailTemplates.CUSTOMER.contains(template) || !templates.exists(template)) {
            log.warn("e-mail request {} dropped: unknown organization, malformed or not a customer template", event.id());
            return;
        }
        platform.run(() -> email.send(org, recipient, template, params));
    }

    void auditRecorded(EventEnvelope event, MessageBus.Delivery delivery) {
        UUID org = organization(event);
        String code = event.text("code");
        if (org == null || !CODE.matcher(code).matches()) {
            log.warn("audit event {} dropped: unknown organization or not a code", event.id());
            return;
        }
        platform.audit(org, cut(event.text("actor"), 120), code, cut(event.text("detail"), 500));
    }

    @SuppressWarnings("unchecked")
    void organizationPurged(EventEnvelope event, MessageBus.Delivery delivery) {
        UUID org = organization(event);
        if (org == null) {
            log.warn("purge confirmation {} dropped: unknown organization", event.id());
            return;
        }
        Object deleted = event.payload().get("deleted");
        String counts = deleted instanceof Map<?, ?> m
                ? ((Map<String, Object>) m).entrySet().stream().map(e -> e.getKey() + " " + e.getValue()).sorted().collect(Collectors.joining(", "))
                : "";
        platform.audit(org, "Plateforme", "SERVICE_DATA_PURGED", cut(event.text("service") + (counts.isEmpty() ? "" : ": " + counts), 500));
    }

    private static String cut(String value, int max) {
        return value.length() > max ? value.substring(0, max) : value;
    }

    @Bean
    MessageBus.Subscription emailRequestsSubscription() {
        return new MessageBus.Subscription(EMAIL_REQUESTS, Set.of(EventTypes.EMAIL_REQUESTED), EMAIL_REQUESTS, this::emailRequested, null);
    }

    @Bean
    MessageBus.Subscription auditSubscription() {
        return new MessageBus.Subscription(AUDIT, Set.of(EventTypes.AUDIT_RECORDED), AUDIT, this::auditRecorded, null);
    }

    @Bean
    MessageBus.Subscription purgeConfirmationsSubscription() {
        return new MessageBus.Subscription(PURGE, Set.of(EventTypes.ORGANIZATION_PURGED), PURGE, this::organizationPurged, null);
    }
}
