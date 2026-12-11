package ma.ensa.platformservice.billing;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * A payment confirmed by a signed provider event: the payment and its invoices are paid, the due
 * date moves past the paid months, then the organization's status follows (see apply()).
 * Runs inside the webhook's transaction, in the PLATFORM context.
 */
@Service
public class PaymentApplication {

    private final JdbcClient jdbc;
    private final Platform platform;
    private final BillingCalendar calendar;
    private final Invoices invoices;
    private final Clock clock;
    private final StatusMachine machine;
    private final PlanChanges planChanges;
    private final ma.ensa.tiko.context.TenantDatabase tenants;
    private final ma.ensa.platformservice.email.EmailSender email;
    private final ma.ensa.platformservice.config.PlatformProperties configuration;

    public PaymentApplication(JdbcClient jdbc, Platform platform, BillingCalendar calendar, Invoices invoices, Clock clock,
                              StatusMachine machine, PlanChanges planChanges, ma.ensa.tiko.context.TenantDatabase tenants,
                              ma.ensa.platformservice.email.EmailSender email, ma.ensa.platformservice.config.PlatformProperties configuration) {
        this.jdbc = jdbc;
        this.platform = platform;
        this.calendar = calendar;
        this.invoices = invoices;
        this.clock = clock;
        this.machine = machine;
        this.planChanges = planChanges;
        this.tenants = tenants;
        this.email = email;
        this.configuration = configuration;
    }

    public void apply(UUID organizationId, UUID paymentId, String actor) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbc.sql("UPDATE payment SET status = 'SUCCEEDED', succeeded_at = ? WHERE id = ?").params(now, paymentId).update();
        record Paid(String number, String kind, LocalDate periodStart) {
        }
        List<Paid> paid = jdbc.sql("""
                        UPDATE invoice SET status = 'PAID', paid_at = ?
                        WHERE status = 'OPEN' AND id IN (SELECT invoice_id FROM payment_invoice WHERE payment_id = ?)
                        RETURNING number, kind, period_start""")
                .params(now, paymentId)
                .query((rs, i) -> new Paid(rs.getString(1), rs.getString(2), rs.getObject(3, LocalDate.class))).list();

        // the next due date: the 1st after the last month paid
        LocalDate due = jdbc.sql("SELECT due_date FROM organization WHERE id = ?").param(organizationId).query(LocalDate.class).optional().orElse(null);
        for (Paid invoice : paid) {
            if (!"UPGRADE".equals(invoice.kind())) {
                LocalDate next = BillingCalendar.firstOfNextMonth(invoice.periodStart());
                if (due == null || next.isAfter(due)) {
                    due = next;
                }
            }
        }
        jdbc.sql("UPDATE organization SET due_date = ? WHERE id = ?").params(due, organizationId).update();
        platform.audit(organizationId, actor, "PAYMENT_RECEIVED", String.join(", ", paid.stream().map(Paid::number).toList()));

        statusAfterPayment(organizationId, actor);
        if (paid.stream().anyMatch(invoice -> "FIRST_MONTH".equals(invoice.kind()))) announceWorkspace(organizationId);
    }

    private void announceWorkspace(UUID id) {
        var scope = new ma.ensa.tiko.context.TenantContext("platform", "", id.toString(), "ACTIVE", "ORG_ADMIN", List.of(), false);
        tenants.as(scope, "", () -> {
        jdbc.sql("""
                SELECT m.email FROM membership m JOIN organization o ON o.id=m.organization_id
                WHERE o.id=? AND o.status='ACTIVE' AND m.role='ORG_ADMIN' AND m.active
                ORDER BY m.created_at,m.id LIMIT 1
                """).param(id).query(String.class).optional().ifPresent(recipient ->
                email.send(id,recipient,"Votre espace Tiko est ouvert",
                        "Connectez-vous avec l’adresse vérifiée lors de l’inscription pour configurer votre organisation.\n\n"
                        + configuration.publicUrl() + "/access"));
        return null;
        });
    }

    /**
     * Back to ACTIVE when nothing due remains (state machine, event PAYMENT_RECEIVED). A MANUAL
     * suspension is not in the table: the payment is recorded, the status stays, the refusal is
     * audited. Once ACTIVE, a downgrade whose date has come applies (the paid period has started).
     */
    private void statusAfterPayment(UUID organizationId, String actor) {
        LocalDate today = calendar.today();
        if (invoices.overdue(organizationId, today)) {
            return;
        }
        if (machine.apply(organizationId, StatusMachine.Event.PAYMENT_RECEIVED, StatusMachine.State.ACTIVE, actor) != StatusMachine.Result.REFUSED) {
            planChanges.applyPendingDowngrade(organizationId, today, actor);
        }
    }
}
