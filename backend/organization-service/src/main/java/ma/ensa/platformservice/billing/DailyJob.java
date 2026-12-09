package ma.ensa.platformservice.billing;

import ma.ensa.platformservice.billing.StatusMachine.Event;
import ma.ensa.platformservice.billing.StatusMachine.Result;
import ma.ensa.platformservice.billing.StatusMachine.State;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * The daily billing job, for one day of the Africa/Casablanca calendar. For each organization:
 * <ol>
 *     <li>cancelled at period end and the due date D reached: CANCELLED (open invoices of the next
 *     periods are voided);</li>
 *     <li>from D-2: the invoice of the month starting on D (at the plan it will be for) and the
 *     D-2 warning e-mail;</li>
 *     <li>on D, ACTIVE: a downgrade scheduled for D applies FIRST, then PAST_DUE if unpaid (full
 *     access, banner, e-mail);</li>
 *     <li>after the last day of grace (D+2 by default, or the date a SUPER_ADMIN extended to),
 *     still unpaid: SUSPENDED (UNPAID);</li>
 *     <li>cancelled for longer than the purge delay: the organization's data is purged.</li>
 * </ol>
 * Running it twice on the same day changes nothing more (unique invoice per period, notification
 * log, transitions to the same state).
 */
@Component
public class DailyJob {

    private static final Logger log = LoggerFactory.getLogger(DailyJob.class);
    static final String ACTOR = "Tâche quotidienne";

    public record Report(LocalDate day, int changed, int purged) {
    }

    record Org(UUID id, State state, LocalDate due, boolean cancelAtPeriodEnd, LocalDate graceUntil, LocalDate cancelledOn, boolean purged,
               String plan, String pendingPlan, LocalDate pendingFrom) {
    }

    private final JdbcClient jdbc;
    private final Platform platform;
    private final TransactionTemplate tx;
    private final BillingCalendar calendar;
    private final Invoices invoices;
    private final StatusMachine machine;
    private final PlanChanges planChanges;
    private final Notifier notifier;
    private final Purge purge;

    public DailyJob(JdbcClient jdbc, Platform platform, TransactionTemplate tx, BillingCalendar calendar, Invoices invoices,
                    StatusMachine machine, PlanChanges planChanges, Notifier notifier, Purge purge) {
        this.jdbc = jdbc;
        this.platform = platform;
        this.tx = tx;
        this.calendar = calendar;
        this.invoices = invoices;
        this.machine = machine;
        this.planChanges = planChanges;
        this.notifier = notifier;
        this.purge = purge;
    }

    /** Every night at 00:05, Casablanca time. */
    @Scheduled(cron = "${platform.billing.daily-cron:0 5 0 * * *}", zone = "Africa/Casablanca")
    public void nightly() {
        Report report = run(calendar.today());
        log.info("daily billing job {}: {} status change(s), {} purge(s)", report.day(), report.changed(), report.purged());
    }

    public Report run(LocalDate day) {
        return run(day, platform.run(() -> jdbc.sql("SELECT organization_id FROM subscription WHERE purged_at IS NULL ORDER BY organization_id")
                .query(UUID.class).list()));
    }

    /** The job for some organizations only (tests share one database). */
    public Report run(LocalDate day, List<UUID> ids) {
        int changed = 0;
        int purged = 0;
        for (UUID id : ids) {
            // one organization, one transaction: a problem with one never blocks the others
            try {
                Integer result = tx.execute(status -> platform.run(() -> handle(id, day)));
                if (result != null && result == 2) {
                    purged++;
                } else if (result != null) {
                    changed += result;
                }
            } catch (RuntimeException e) {
                log.error("daily billing job: organization {} failed: {}", id, e.toString());
            }
        }
        return new Report(day, changed, purged);
    }

    /** @return 0 nothing, 1 a status changed, 2 purged */
    private int handle(UUID id, LocalDate day) {
        Org org = load(id);
        if (org.state() == State.CANCELLED) {
            if (org.cancelledOn() != null && !day.isBefore(calendar.purgeDay(org.cancelledOn())) && !org.purged()) {
                purge.organization(id);
                return 2;
            }
            return 0;
        }
        if (org.state() == State.PENDING_PAYMENT || org.due() == null) {
            return 0;
        }
        LocalDate due = org.due();
        int changes = 0;

        // 1. cancellation at the end of the paid period
        if (org.cancelAtPeriodEnd() && !day.isBefore(due)) {
            if (machine.apply(id, Event.PERIOD_END_CANCELLATION, State.CANCELLED, ACTOR) == Result.CHANGED) {
                jdbc.sql("UPDATE subscription SET cancelled_on = ? WHERE organization_id = ?").params(due, id).update();
                invoices.voidOpenFrom(id, due);
                return 1;
            }
            return 0;
        }

        // 2. from D-2: next month's invoice, at the plan it will be for, and the warning
        if (!org.cancelAtPeriodEnd() && (org.state() == State.ACTIVE) && !day.isBefore(calendar.warningDay(due))) {
            String plan = org.pendingPlan() != null && !org.pendingFrom().isAfter(due) ? org.pendingPlan() : org.plan();
            Invoices.Invoice next = invoices.monthly(id, plan, due);
            if (day.isBefore(due) && "OPEN".equals(next.status())) {
                notifier.send(id, Notifier.Code.DUE_SOON, due);
            }
        }

        // 3. D: the scheduled downgrade first, then PAST_DUE when unpaid
        if (org.state() == State.ACTIVE && !day.isBefore(due)) {
            planChanges.applyPendingDowngrade(id, day, ACTOR);
            if (invoices.overdue(id, day) && machine.apply(id, Event.DUE_DATE_UNPAID, State.PAST_DUE, ACTOR) == Result.CHANGED) {
                changes++;
            }
        }

        // 4. after the grace days: SUSPENDED (UNPAID)
        if (machine.current(id) == State.PAST_DUE) {
            LocalDate lastGraceDay = org.graceUntil() != null ? org.graceUntil() : calendar.lastGraceDay(due);
            if (day.isAfter(lastGraceDay) && machine.apply(id, Event.GRACE_EXPIRED, State.SUSPENDED_UNPAID, ACTOR) == Result.CHANGED) {
                changes++;
            }
        }
        return changes;
    }

    private Org load(UUID id) {
        return jdbc.sql("""
                        SELECT o.status, o.suspension_reason, o.due_date, s.cancel_at_period_end, s.grace_until, s.cancelled_on, s.purged_at IS NOT NULL,
                               o.plan_code, o.pending_plan_code, o.pending_plan_from
                        FROM organization o JOIN subscription s ON s.organization_id = o.id WHERE o.id = ?""")
                .param(id)
                .query((rs, i) -> new Org(id, State.of(rs.getString(1), rs.getString(2)), rs.getObject(3, LocalDate.class), rs.getBoolean(4),
                        rs.getObject(5, LocalDate.class), rs.getObject(6, LocalDate.class), rs.getBoolean(7), rs.getString(8), rs.getString(9),
                        rs.getObject(10, LocalDate.class)))
                .single();
    }
}
