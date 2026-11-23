package ma.ensa.platformservice.provider;

import ma.ensa.platformservice.billing.BillingCalendar;
import ma.ensa.platformservice.billing.Invoices;
import ma.ensa.platformservice.billing.Platform;
import ma.ensa.platformservice.billing.StatusMachine;
import ma.ensa.platformservice.billing.StatusMachine.Event;
import ma.ensa.platformservice.billing.StatusMachine.Result;
import ma.ensa.platformservice.billing.StatusMachine.State;
import ma.ensa.platformservice.web.ApiException;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * What the provider (SUPER_ADMIN, SUPPORT) sees and does. It sees organizations as customers:
 * name, type, plan, status, dates and usage COUNTERS. It never sees an end customer's name,
 * e-mail, ticket or appointment, nor the organization's staff names or e-mails: no query here
 * selects them, and the other services give a caller without organization nothing (row-level
 * security). Status changes go through the state machine like every other.
 */
@Service
// a refused transition answers 409 but its TRANSITION_REFUSED audit line must stay
@Transactional(noRollbackFor = ApiException.class)
public class ProviderService {

    public record Usage(long sites, long activeStaff) {
    }

    public record OrganizationSummary(UUID id, String name, String type, String plan, String pendingPlan, String status,
                                      String suspensionReason, LocalDate dueDate, LocalDate graceUntil, boolean cancelAtPeriodEnd,
                                      OffsetDateTime createdAt, Usage usage, OffsetDateTime supportAccessUntil) {
    }

    private final JdbcClient jdbc;
    private final Platform platform;
    private final StatusMachine machine;
    private final Invoices invoices;
    private final BillingCalendar calendar;
    private final java.time.Clock clock;
    private final ma.ensa.tiko.messaging.Outbox outbox;

    public ProviderService(JdbcClient jdbc, Platform platform, StatusMachine machine, Invoices invoices, BillingCalendar calendar, java.time.Clock clock,
                           ma.ensa.tiko.messaging.Outbox outbox) {
        this.outbox = outbox;
        this.clock = clock;
        this.jdbc = jdbc;
        this.platform = platform;
        this.machine = machine;
        this.invoices = invoices;
        this.calendar = calendar;
    }

    @Transactional(readOnly = true)
    public List<OrganizationSummary> organizations() {
        TenantContextHolder.require().requirePlatformRole(TenantContext.SUPER_ADMIN, TenantContext.SUPPORT);
        return platform.run(() -> jdbc.sql("""
                        SELECT o.id, o.name, o.type, o.plan_code, o.pending_plan_code, o.status, o.suspension_reason, o.due_date,
                               s.grace_until, coalesce(s.cancel_at_period_end, false) AS cancel_at_period_end, o.created_at,
                               (SELECT count(*) FROM site x WHERE x.organization_id = o.id AND NOT x.read_only) AS sites,
                               (SELECT count(*) FROM membership m WHERE m.organization_id = o.id AND m.active AND NOT m.read_only AND m.role <> 'ORG_ADMIN') AS staff,
                               (SELECT max(g.expires_at) FROM support_grant g WHERE g.organization_id = o.id AND g.revoked_at IS NULL AND g.expires_at > :now) AS support_until
                        FROM organization o LEFT JOIN subscription s ON s.organization_id = o.id
                        WHERE s.purged_at IS NULL
                        ORDER BY o.created_at DESC""")
                .param("now", OffsetDateTime.now(clock))
                .query((rs, i) -> new OrganizationSummary((UUID) rs.getObject("id"), rs.getString("name"), rs.getString("type"),
                        rs.getString("plan_code"), rs.getString("pending_plan_code"), rs.getString("status"), rs.getString("suspension_reason"),
                        rs.getObject("due_date", LocalDate.class), rs.getObject("grace_until", LocalDate.class), rs.getBoolean("cancel_at_period_end"),
                        rs.getObject("created_at", OffsetDateTime.class), new Usage(rs.getLong("sites"), rs.getLong("staff")),
                        rs.getObject("support_until", OffsetDateTime.class)))
                .list());
    }

    /** An e-mail that failed after the last attempt: the template only, never the recipient or the content. */
    public record FailedEmail(UUID id, UUID organizationId, String organizationName, String template, int attempts, String lastError,
                              OffsetDateTime createdAt) {
    }

    @Transactional(readOnly = true)
    public List<FailedEmail> failedEmails() {
        TenantContextHolder.require().requirePlatformRole(TenantContext.SUPER_ADMIN, TenantContext.SUPPORT);
        return platform.run(() -> jdbc.sql("""
                        SELECT e.id, e.organization_id, o.name, e.template, e.attempts, e.last_error, e.created_at
                        FROM email_outbox e JOIN organization o ON o.id = e.organization_id
                        WHERE e.status = 'FAILED' ORDER BY e.created_at DESC LIMIT 200""")
                .query((rs, i) -> new FailedEmail((UUID) rs.getObject(1), (UUID) rs.getObject(2), rs.getString(3), rs.getString(4),
                        rs.getInt(5), rs.getString(6), rs.getObject(7, OffsetDateTime.class)))
                .list());
    }

    /** SUPER_ADMIN: the e-mail is queued again (a new EmailQueued event), e.g. once the SMTP server is fixed. */
    public List<FailedEmail> resendEmail(UUID emailId) {
        TenantContext caller = superAdmin();
        platform.run(() -> {
            UUID org = jdbc.sql("SELECT organization_id FROM email_outbox WHERE id = ? AND status = 'FAILED'").param(emailId)
                    .query(UUID.class).optional().orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND"));
            jdbc.sql("UPDATE email_outbox SET status = 'QUEUED', attempts = 0, last_error = NULL WHERE id = ?").param(emailId).update();
            outbox.add(ma.ensa.tiko.messaging.EventTypes.EMAIL_QUEUED, 1, org.toString(), java.util.Map.of("emailId", emailId.toString()));
            platform.audit(org, actor(caller), "EMAIL_RESENT", emailId.toString());
        });
        return failedEmails();
    }

    /** A provider event ignored as stale (out of order): maybe a real payment, a human must check it. */
    public record PaymentToReview(String eventId, UUID organizationId, String organizationName, OffsetDateTime eventCreatedAt,
                                  OffsetDateTime receivedAt, UUID paymentId, Integer amountMinor, String paymentStatus) {
    }

    @Transactional(readOnly = true)
    public List<PaymentToReview> paymentsToReview() {
        TenantContextHolder.require().requirePlatformRole(TenantContext.SUPER_ADMIN, TenantContext.SUPPORT);
        return platform.run(() -> jdbc.sql("""
                        SELECT w.event_id, w.organization_id, o.name, w.event_created_at, w.received_at, w.payment_id, p.amount_minor, p.status
                        FROM webhook_event w LEFT JOIN organization o ON o.id = w.organization_id LEFT JOIN payment p ON p.id = w.payment_id
                        WHERE w.outcome = 'IGNORED_STALE' AND w.reviewed_at IS NULL ORDER BY w.received_at""")
                .query((rs, i) -> new PaymentToReview(rs.getString(1), (UUID) rs.getObject(2), rs.getString(3),
                        rs.getObject(4, OffsetDateTime.class), rs.getObject(5, OffsetDateTime.class), (UUID) rs.getObject(6),
                        (Integer) rs.getObject(7), rs.getString(8)))
                .list());
    }

    /** A SUPER_ADMIN has checked it (with the provider's dashboard) and settled it by hand if needed. */
    public List<PaymentToReview> resolveReview(String eventId) {
        TenantContext caller = superAdmin();
        UUID organizationId = platform.run(() -> jdbc.sql("""
                        UPDATE webhook_event SET reviewed_at = now(), reviewed_by = ?
                        WHERE event_id = ? AND outcome = 'IGNORED_STALE' AND reviewed_at IS NULL RETURNING organization_id""")
                .params(actor(caller), eventId).query(UUID.class).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND")));
        platform.audit(organizationId, actor(caller), "PAYMENT_REVIEWED", eventId);
        return paymentsToReview();
    }

    /** A MANUAL suspension. A payment does not lift it; only lift() does. */
    public OrganizationSummary suspend(UUID organizationId) {
        TenantContext caller = superAdmin();
        change(organizationId, Event.SUSPEND_MANUAL, State.SUSPENDED_MANUAL, caller);
        return one(organizationId);
    }

    /** Lifts a MANUAL suspension; the status then follows what is owed (ACTIVE, PAST_DUE or SUSPENDED/UNPAID). */
    public OrganizationSummary lift(UUID organizationId) {
        TenantContext caller = superAdmin();
        LocalDate today = calendar.today();
        LocalDate oldest = invoices.oldestOverdue(organizationId, today);
        LocalDate graceUntil = graceUntil(organizationId);
        State to = oldest == null ? State.ACTIVE
                : today.isAfter(graceUntil != null ? graceUntil : calendar.lastGraceDay(oldest)) ? State.SUSPENDED_UNPAID : State.PAST_DUE;
        change(organizationId, Event.LIFT_MANUAL, to, caller);
        return one(organizationId);
    }

    /** More days before the suspension for non-payment (at most 30 days from today). */
    public OrganizationSummary extendGrace(UUID organizationId, LocalDate until) {
        TenantContext caller = superAdmin();
        LocalDate today = calendar.today();
        if (until == null || !until.isAfter(today) || until.isAfter(today.plusDays(30))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID");
        }
        // the transition first: when refused, nothing else is written (the refusal itself is kept in the audit log)
        change(organizationId, Event.GRACE_EXTENDED, State.PAST_DUE, caller);
        platform.run(() -> jdbc.sql("UPDATE subscription SET grace_until = ? WHERE organization_id = ?").params(until, organizationId).update());
        platform.audit(organizationId, actor(caller), "GRACE_EXTENDED", until.toString());
        return one(organizationId);
    }

    private void change(UUID organizationId, Event event, State to, TenantContext caller) {
        exists(organizationId);
        if (machine.apply(organizationId, event, to, actor(caller)) == Result.REFUSED) {
            throw new ApiException(HttpStatus.CONFLICT, "TRANSITION_REFUSED");
        }
    }

    private LocalDate graceUntil(UUID organizationId) {
        return platform.run(() -> jdbc.sql("SELECT grace_until FROM subscription WHERE organization_id = ?").param(organizationId)
                .query(LocalDate.class).optional().orElse(null));
    }

    private void exists(UUID organizationId) {
        boolean found = platform.run(() -> jdbc.sql("SELECT count(*) FROM organization WHERE id = ?").param(organizationId).query(Long.class).single()) > 0;
        if (!found) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND");
        }
    }

    private OrganizationSummary one(UUID organizationId) {
        return organizations().stream().filter(o -> o.id().equals(organizationId)).findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND"));
    }

    private static TenantContext superAdmin() {
        return TenantContextHolder.require().requirePlatformRole(TenantContext.SUPER_ADMIN);
    }

    private static String actor(TenantContext caller) {
        return caller.email().isEmpty() ? "Super admin" : caller.email();
    }
}
