package ma.ensa.platformservice.billing;

import ma.ensa.platformservice.billing.Invoices.Invoice;
import ma.ensa.platformservice.config.PlatformProperties;
import ma.ensa.platformservice.web.ApiException;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * The organization's own billing, for its ORG_ADMIN: what is owed, paying it, changing plan,
 * cancelling at the period end. Status and dates are computed HERE, on the server's clock
 * (Africa/Casablanca): the web app shows them, it never computes them.
 */
@Service
// a refused change answers 4xx; nothing it wrote before the refusal must stay, except audit lines written by the state machine
@Transactional
public class OrganizationBilling {

    /** NONE, DUE_SOON (from D-2, unpaid), PAST_DUE (grace days: full access, banner). */
    public record Notice(String notice, LocalDate dueDate, LocalDate suspendOn) {
        public static final Notice NONE = new Notice("NONE", null, null);
    }

    public record Overview(String plan, String pendingPlan, LocalDate pendingFrom, String status, String suspensionReason,
                           LocalDate dueDate, boolean cancelAtPeriodEnd, LocalDate cancelledOn, boolean selectionRequired,
                           boolean canPay, boolean canChangePlan, Notice notice, List<Invoice> invoices, String provider) {
    }

    private final JdbcClient jdbc;
    private final Platform platform;
    private final BillingCalendar calendar;
    private final Invoices invoices;
    private final Payments payments;
    private final PlanChanges plans;
    private final PlatformProperties properties;
    private final ma.ensa.platformservice.billing.provider.PaymentProvider provider;

    public OrganizationBilling(JdbcClient jdbc, Platform platform, BillingCalendar calendar, Invoices invoices, Payments payments,
                               PlanChanges plans, PlatformProperties properties,
                               ma.ensa.platformservice.billing.provider.PaymentProvider provider) {
        this.jdbc = jdbc;
        this.platform = platform;
        this.calendar = calendar;
        this.invoices = invoices;
        this.payments = payments;
        this.plans = plans;
        this.properties = properties;
        this.provider = provider;
    }

    record Row(String plan, String pendingPlan, LocalDate pendingFrom, String status, String reason, LocalDate due, boolean cancel,
               LocalDate cancelledOn, boolean selection, LocalDate graceUntil) {
    }

    private Row row(UUID organizationId) {
        return platform.run(() -> jdbc.sql("""
                        SELECT o.plan_code, o.pending_plan_code, o.pending_plan_from, o.status, o.suspension_reason, o.due_date,
                               coalesce(s.cancel_at_period_end, false), s.cancelled_on, o.selection_required, s.grace_until
                        FROM organization o LEFT JOIN subscription s ON s.organization_id = o.id WHERE o.id = ?""")
                .param(organizationId)
                .query((rs, i) -> new Row(rs.getString(1), rs.getString(2), rs.getObject(3, LocalDate.class), rs.getString(4), rs.getString(5),
                        rs.getObject(6, LocalDate.class), rs.getBoolean(7), rs.getObject(8, LocalDate.class), rs.getBoolean(9),
                        rs.getObject(10, LocalDate.class)))
                .optional().orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND")));
    }

    /** The banner every member sees (D-2 warning, PAST_DUE with the suspension date). */
    @Transactional(readOnly = true)
    public Notice notice(UUID organizationId) {
        Row r = row(organizationId);
        LocalDate today = calendar.today();
        if ("PAST_DUE".equals(r.status())) {
            LocalDate oldest = invoices.oldestOverdue(organizationId, today);
            LocalDate due = oldest != null ? oldest : r.due();
            LocalDate lastGrace = r.graceUntil() != null ? r.graceUntil() : due == null ? today : calendar.lastGraceDay(due);
            return new Notice("PAST_DUE", due, lastGrace.plusDays(1));
        }
        if ("ACTIVE".equals(r.status()) && r.due() != null && !r.cancel() && !today.isBefore(calendar.warningDay(r.due())) && today.isBefore(r.due())) {
            return new Notice("DUE_SOON", r.due(), null);
        }
        return Notice.NONE;
    }

    @Transactional(readOnly = true)
    public Overview overview() {
        UUID org = admin();
        Row r = row(org);
        List<Invoice> all = platform.run(() -> jdbc.sql("SELECT * FROM invoice WHERE organization_id = ? ORDER BY issued_at DESC, number DESC")
                .param(org).query(Invoices::invoiceRow).list());
        boolean owes = all.stream().anyMatch(i -> "OPEN".equals(i.status()));
        // a MANUAL suspension is lifted by the platform only: paying is not offered there
        boolean canPay = owes && !("SUSPENDED".equals(r.status()) && "MANUAL".equals(r.reason())) && !"CANCELLED".equals(r.status());
        return new Overview(r.plan(), r.pendingPlan(), r.pendingFrom(), r.status(), r.reason(), r.due(), r.cancel(), r.cancelledOn(),
                r.selection(), canPay, PlanChanges.planChangeAllowed(r.status()), notice(org), all, provider.code());
    }

    public Payments.Started checkout() {
        UUID org = admin();
        Overview current = overview();
        if (!current.canPay()) {
            throw new ApiException(HttpStatus.CONFLICT, "NOTHING_TO_PAY");
        }
        return payments.startCheckout(org, "Tiko " + current.plan(), properties.publicUrl() + "/app/plan?return=payment",
                properties.publicUrl() + "/app/plan");
    }

    @Transactional(readOnly = true)
    public PlanChanges.Change preview(String plan) {
        return plans.preview(admin(), plan);
    }

    public PlanChanges.Change change(String plan) {
        UUID org = admin();
        return plans.change(org, plan, actor());
    }

    /** Cancellation takes effect at the end of the paid period (the next due date); until then, nothing changes. */
    public Overview cancelAtPeriodEnd(boolean cancel) {
        UUID org = admin();
        Row r = row(org);
        if (!List.of("ACTIVE", "PAST_DUE").contains(r.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "PLAN_CHANGE_BLOCKED");
        }
        platform.run(() -> jdbc.sql("UPDATE subscription SET cancel_at_period_end = ? WHERE organization_id = ?").params(cancel, org).update());
        if (cancel) {
            // the next month will not be billed
            invoices.voidOpenFrom(org, r.due() == null ? calendar.today() : r.due());
        }
        platform.audit(org, actor(), cancel ? "CANCELLATION_SCHEDULED" : "CANCELLATION_WITHDRAWN", r.due() == null ? "" : r.due().toString());
        return overview();
    }

    @Transactional(readOnly = true)
    public PlanChanges.Choice choice() {
        return plans.choice(admin(), TenantContextHolder.require().subject());
    }

    public PlanChanges.Choice confirm(List<UUID> sites, List<UUID> staff) {
        UUID org = admin();
        return plans.confirm(org, TenantContextHolder.require().subject(), sites, staff, actor());
    }

    private static UUID admin() {
        return UUID.fromString(TenantContextHolder.require().requireRole(TenantContext.ORG_ADMIN).organizationId());
    }

    private static String actor() {
        TenantContext caller = TenantContextHolder.require();
        return caller.email().isEmpty() ? caller.subject() : caller.email();
    }
}
