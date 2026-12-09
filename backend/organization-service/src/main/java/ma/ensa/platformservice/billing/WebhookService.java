package ma.ensa.platformservice.billing;

import ma.ensa.platformservice.billing.provider.PaymentProvider;
import ma.ensa.platformservice.billing.provider.PaymentProvider.ProviderEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * The provider's signed events. The signature is checked on the raw body BEFORE anything is
 * read or stored. Then, in one transaction:
 * <ol>
 *     <li>an event id seen before is a duplicate: nothing changes (the provider retries, replays);</li>
 *     <li>an unknown type is recorded and ignored;</li>
 *     <li>an event older than the newest one already applied for the organization is stale
 *     (events can arrive out of order): recorded and ignored;</li>
 *     <li>a payment already applied is not applied twice;</li>
 *     <li>otherwise the payment is applied (PaymentApplication).</li>
 * </ol>
 */
@Service
public class WebhookService {

    private static final Logger log = LoggerFactory.getLogger(WebhookService.class);

    public enum Outcome { APPLIED, DUPLICATE, IGNORED_STALE, IGNORED_ALREADY_PAID, IGNORED_UNKNOWN_TYPE, IGNORED_NOT_PAID, IGNORED_UNKNOWN_PAYMENT }

    private final PaymentProvider provider;
    private final JdbcClient jdbc;
    private final Platform platform;
    private final TransactionTemplate tx;
    private final PaymentApplication payments;
    private final Clock clock;

    public WebhookService(PaymentProvider provider, JdbcClient jdbc, Platform platform, TransactionTemplate tx,
                          PaymentApplication payments, Clock clock) {
        this.provider = provider;
        this.jdbc = jdbc;
        this.platform = platform;
        this.tx = tx;
        this.payments = payments;
        this.clock = clock;
    }

    /** @throws PaymentProvider.InvalidSignatureException when the signature does not hold (nothing is stored) */
    public Outcome handle(byte[] rawBody, String signature) {
        ProviderEvent event = provider.verify(rawBody, signature);
        Outcome outcome = tx.execute(status -> platform.run(() -> process(event)));
        log.info("provider event {} ({}): {}", event.id(), event.type(), outcome);
        return outcome;
    }

    private Outcome process(ProviderEvent event) {
        int fresh = jdbc.sql("""
                        INSERT INTO webhook_event (event_id, provider, type, event_created_at, received_at, outcome)
                        VALUES (?, ?, ?, ?, ?, 'APPLIED') ON CONFLICT (event_id) DO NOTHING""")
                .params(event.id(), provider.code(), truncate(event.type(), 80), event.createdAt().atOffset(ZoneOffset.UTC), OffsetDateTime.now(clock))
                .update();
        if (fresh == 0) {
            return Outcome.DUPLICATE;
        }
        if (!event.isCheckoutCompleted()) {
            return record(event, null, Outcome.IGNORED_UNKNOWN_TYPE);
        }
        record Payment(UUID id, UUID organizationId, String status) {
        }
        Payment payment = event.paymentId() == null ? null : jdbc.sql(
                        "SELECT id, organization_id, status FROM payment WHERE id = ? AND provider = ? AND provider_ref = ? FOR UPDATE")
                .params(event.paymentId(), provider.code(), event.providerRef())
                .query((rs, i) -> new Payment((UUID) rs.getObject(1), (UUID) rs.getObject(2), rs.getString(3)))
                .optional().orElse(null);
        if (payment == null) {
            return record(event, null, Outcome.IGNORED_UNKNOWN_PAYMENT);
        }
        if (!event.paid()) {
            return record(event, payment.organizationId(), Outcome.IGNORED_NOT_PAID);
        }
        Instant lastApplied = jdbc.sql("SELECT last_event_at FROM subscription WHERE organization_id = ? FOR UPDATE")
                .param(payment.organizationId()).query(OffsetDateTime.class).optional().map(OffsetDateTime::toInstant).orElse(null);
        if (lastApplied != null && event.createdAt().isBefore(lastApplied)) {
            // maybe a real payment that arrived late: a human must check it (provider API: payments to review)
            jdbc.sql("UPDATE webhook_event SET payment_id = ? WHERE event_id = ?").params(payment.id(), event.id()).update();
            platform.audit(payment.organizationId(), "Plateforme", "PAYMENT_TO_REVIEW", "STALE " + event.id());
            return record(event, payment.organizationId(), Outcome.IGNORED_STALE);
        }
        if ("SUCCEEDED".equals(payment.status())) {
            return record(event, payment.organizationId(), Outcome.IGNORED_ALREADY_PAID);
        }
        jdbc.sql("UPDATE subscription SET last_event_at = ? WHERE organization_id = ?")
                .params(event.createdAt().atOffset(ZoneOffset.UTC), payment.organizationId()).update();
        payments.apply(payment.organizationId(), payment.id(), "Plateforme");
        return record(event, payment.organizationId(), Outcome.APPLIED);
    }

    private Outcome record(ProviderEvent event, UUID organizationId, Outcome outcome) {
        jdbc.sql("UPDATE webhook_event SET outcome = ?, organization_id = ? WHERE event_id = ?")
                .params(outcome.name(), organizationId, event.id()).update();
        return outcome;
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
