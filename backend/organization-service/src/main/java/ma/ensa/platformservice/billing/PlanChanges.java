package ma.ensa.platformservice.billing;

import ma.ensa.platformservice.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Plan changes, ported from the prototype's rules (frontend api-memory.ts, whose tests are the
 * specification):
 * <ul>
 *     <li>no plan change at all while PAST_DUE or SUSPENDED (nor before the first payment, nor once cancelled);</li>
 *     <li>upgrade: immediate; the price difference for the rest of the month is invoiced pro rata;
 *     read-only sites and staff come back within the new limits;</li>
 *     <li>downgrade: at the next due date. Over the new limits, a default selection stays active
 *     and the ORG_ADMIN must confirm what stays active; the rest becomes read-only; nothing is deleted.
 *     While PAST_DUE or SUSPENDED it waits for the payment.</li>
 * </ul>
 * Writes run in the PLATFORM context: plan and selection are guarded like the status (V3).
 */
@Service
public class PlanChanges {

    public record Plan(String code, int rank, Integer maxSites, Integer maxStaff, List<String> modules) {
    }

    public record Change(String effective, String plan, LocalDate date, Integer amountMinor) {
    }

    public record Choice(boolean required, String plan, Integer maxSites, Integer maxStaff, List<Item> sites, List<Item> staff) {
    }

    public record Item(UUID id, String name, String role, boolean readOnly, boolean you) {
    }

    record Org(UUID id, String plan, String pendingPlan, LocalDate pendingFrom, String status, LocalDate due, boolean selectionRequired) {
    }

    private final JdbcClient jdbc;
    private final Platform platform;
    private final Invoices invoices;
    private final BillingCalendar calendar;

    public PlanChanges(JdbcClient jdbc, Platform platform, Invoices invoices, BillingCalendar calendar) {
        this.jdbc = jdbc;
        this.platform = platform;
        this.invoices = invoices;
        this.calendar = calendar;
    }

    static boolean planChangeAllowed(String status) {
        return "ACTIVE".equals(status);
    }

    /** What a change would do, without doing it (the screen's prorata preview). */
    public Change preview(UUID organizationId, String target) {
        Org org = org(organizationId);
        check(org, target);
        Plan from = plan(org.plan());
        Plan to = plan(target);
        LocalDate today = calendar.today();
        if (to.rank() > from.rank()) {
            Integer a = invoices.monthlyPrice(from.code());
            Integer b = invoices.monthlyPrice(to.code());
            return new Change("NOW", to.code(), today, a == null || b == null ? null : BillingCalendar.prorata(Math.max(0, b - a), today));
        }
        return new Change("NEXT_DUE_DATE", to.code(), nextDue(org, today), invoices.monthlyPrice(to.code()));
    }

    public Change change(UUID organizationId, String target, String actor) {
        return platform.run(() -> {
            Org org = org(organizationId);
            check(org, target);
            Plan from = plan(org.plan());
            Plan to = plan(target);
            LocalDate today = calendar.today();
            if (to.rank() > from.rank()) {
                jdbc.sql("UPDATE organization SET plan_code = ?, pending_plan_code = NULL, pending_plan_from = NULL WHERE id = ?")
                        .params(to.code(), organizationId).update();
                restoreWithinLimits(organizationId, to);
                Invoices.Invoice upgrade = invoices.upgrade(organizationId, from.code(), to.code(), today, org.due());
                repriceNextMonth(organizationId, org.due(), to.code());
                platform.audit(organizationId, actor, "PLAN_UPGRADED", from.code() + " -> " + to.code() + " " + today);
                return new Change("NOW", to.code(), today, upgrade.amountMinor());
            }
            LocalDate when = nextDue(org, today);
            jdbc.sql("UPDATE organization SET pending_plan_code = ?, pending_plan_from = ? WHERE id = ?")
                    .params(to.code(), when, organizationId).update();
            repriceNextMonth(organizationId, when, to.code());
            platform.audit(organizationId, actor, "PLAN_DOWNGRADE_SCHEDULED", from.code() + " -> " + to.code() + " " + when);
            return new Change("NEXT_DUE_DATE", to.code(), when, invoices.monthlyPrice(to.code()));
        });
    }

    /**
     * The scheduled downgrade, once its date is reached, for an ACTIVE organization only (while
     * PAST_DUE or SUSPENDED it waits for the payment).
     */
    public boolean applyPendingDowngrade(UUID organizationId, LocalDate day, String actor) {
        return platform.run(() -> {
            Org org = org(organizationId);
            if (org.pendingPlan() == null || org.pendingFrom() == null || day.isBefore(org.pendingFrom()) || !planChangeAllowed(org.status())) {
                return false;
            }
            Plan plan = plan(org.pendingPlan());
            jdbc.sql("UPDATE organization SET plan_code = ?, pending_plan_code = NULL, pending_plan_from = NULL WHERE id = ?")
                    .params(plan.code(), organizationId).update();
            platform.audit(organizationId, actor, "PLAN_DOWNGRADE_APPLIED", org.plan() + " -> " + plan.code());
            List<UUID> sites = activeSites(organizationId);
            List<UUID> admins = activeAdmins(organizationId);
            List<UUID> staff = activeCountedStaff(organizationId);
            boolean overSites = plan.maxSites() != null && sites.size() > plan.maxSites();
            boolean overStaff = plan.maxStaff() != null && staff.size() > plan.maxStaff();
            if (overSites || overStaff) {
                // default until the admin chooses: the oldest sites; every ORG_ADMIN (they are not counted), then the oldest staff
                List<UUID> keepSites = sites.subList(0, plan.maxSites() == null ? sites.size() : Math.min(plan.maxSites(), sites.size()));
                List<UUID> keepStaff = new ArrayList<>(admins);
                keepStaff.addAll(staff.subList(0, plan.maxStaff() == null ? staff.size() : Math.min(plan.maxStaff(), staff.size())));
                select(organizationId, keepSites, keepStaff);
                jdbc.sql("UPDATE organization SET selection_required = true WHERE id = ?").param(organizationId).update();
                platform.audit(organizationId, actor, "SELECTION_REQUIRED",
                        (sites.size() - keepSites.size()) + " site(s), " + (staff.size() - keepStaff.size()) + " member(s) read-only");
            }
            return true;
        });
    }

    public Choice choice(UUID organizationId, String callerSubject) {
        return platform.run(() -> {
            Org org = org(organizationId);
            Plan plan = plan(org.plan());
            List<Item> sites = jdbc.sql("SELECT id, name, read_only FROM site WHERE organization_id = ? ORDER BY created_at, name")
                    .param(organizationId).query((rs, i) -> new Item((UUID) rs.getObject(1), rs.getString(2), null, rs.getBoolean(3), false)).list();
            List<Item> staff = jdbc.sql("""
                            SELECT id, display_name, role, read_only, user_subject FROM membership
                            WHERE organization_id = ? AND active ORDER BY (role = 'ORG_ADMIN') DESC, created_at""")
                    .param(organizationId).query((rs, i) -> new Item((UUID) rs.getObject(1), rs.getString(2), rs.getString(3), rs.getBoolean(4),
                            rs.getString(5).equals(callerSubject))).list();
            return new Choice(org.selectionRequired(), plan.code(), plan.maxSites(), plan.maxStaff(), sites, staff);
        });
    }

    /** The ORG_ADMIN chooses what stays active. They stay active themselves, so the organization keeps an admin. */
    public Choice confirm(UUID organizationId, String callerSubject, List<UUID> siteIds, List<UUID> staffIds, String actor) {
        return platform.run(() -> {
            Org org = org(organizationId);
            Plan plan = plan(org.plan());
            Set<UUID> sites = Set.copyOf(jdbc.sql("SELECT id FROM site WHERE organization_id = ?").param(organizationId).query(UUID.class).list());
            Set<UUID> members = Set.copyOf(jdbc.sql("SELECT id FROM membership WHERE organization_id = ? AND active").param(organizationId).query(UUID.class).list());
            Set<UUID> counted = Set.copyOf(jdbc.sql("SELECT id FROM membership WHERE organization_id = ? AND active AND role <> 'ORG_ADMIN'")
                    .param(organizationId).query(UUID.class).list());
            UUID you = jdbc.sql("SELECT id FROM membership WHERE organization_id = ? AND user_subject = ?").params(organizationId, callerSubject)
                    .query(UUID.class).optional().orElse(null);
            List<UUID> validSites = siteIds.stream().distinct().filter(sites::contains).toList();
            List<UUID> validStaff = staffIds.stream().distinct().filter(members::contains).toList();
            if (validSites.isEmpty() || you == null || !validStaff.contains(you)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID");
            }
            long countedStaff = validStaff.stream().filter(counted::contains).count();
            if ((plan.maxSites() != null && validSites.size() > plan.maxSites()) || (plan.maxStaff() != null && countedStaff > plan.maxStaff())) {
                throw new ApiException(HttpStatus.CONFLICT, "PLAN_LIMIT");
            }
            select(organizationId, validSites, validStaff);
            jdbc.sql("UPDATE organization SET selection_required = false WHERE id = ?").param(organizationId).update();
            platform.audit(organizationId, actor, "SELECTION_CONFIRMED", validSites.size() + " site(s), " + validStaff.size() + " member(s) active");
            return choice(organizationId, callerSubject);
        });
    }

    // ---------------------------------------------------------------- helpers

    private void check(Org org, String target) {
        if (!planChangeAllowed(org.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "PLAN_CHANGE_BLOCKED");
        }
        if (target == null || target.equals(org.plan())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID");
        }
        plan(target);
    }

    private LocalDate nextDue(Org org, LocalDate today) {
        return org.due() != null && !org.due().isBefore(today) ? org.due() : BillingCalendar.firstOfNextMonth(today);
    }

    /** The next month's invoice, if already issued (D-2) and unpaid, follows the plan it will be for. */
    private void repriceNextMonth(UUID organizationId, LocalDate due, String plan) {
        if (due == null) {
            return;
        }
        jdbc.sql("UPDATE invoice SET plan_code = ?, amount_minor = ? WHERE organization_id = ? AND kind = 'MONTHLY' AND period_start = ? AND status = 'OPEN'")
                .params(plan, invoices.monthlyPrice(plan), organizationId, due).update();
    }

    private void select(UUID organizationId, List<UUID> keepSites, List<UUID> keepStaff) {
        jdbc.sql("UPDATE site SET read_only = NOT (id = ANY (?)) WHERE organization_id = ?")
                .params(keepSites.toArray(UUID[]::new), organizationId).update();
        jdbc.sql("UPDATE membership SET read_only = NOT (id = ANY (?)) WHERE organization_id = ? AND active")
                .params(keepStaff.toArray(UUID[]::new), organizationId).update();
    }

    /** After an upgrade, read-only sites and staff come back, oldest first, up to the new limits. */
    private void restoreWithinLimits(UUID organizationId, Plan plan) {
        List<UUID> readOnlySites = jdbc.sql("SELECT id FROM site WHERE organization_id = ? AND read_only ORDER BY created_at").param(organizationId).query(UUID.class).list();
        int activeSites = activeSites(organizationId).size();
        for (UUID site : readOnlySites) {
            if (plan.maxSites() == null || activeSites < plan.maxSites()) {
                jdbc.sql("UPDATE site SET read_only = false WHERE id = ?").param(site).update();
                activeSites++;
            }
        }
        // read-only admins come back first and are not counted; then staff, within the limit
        jdbc.sql("UPDATE membership SET read_only = false WHERE organization_id = ? AND active AND read_only AND role = 'ORG_ADMIN'").param(organizationId).update();
        List<UUID> readOnlyStaff = jdbc.sql("SELECT id FROM membership WHERE organization_id = ? AND active AND read_only ORDER BY created_at")
                .param(organizationId).query(UUID.class).list();
        int activeStaff = activeCountedStaff(organizationId).size();
        for (UUID member : readOnlyStaff) {
            if (plan.maxStaff() == null || activeStaff < plan.maxStaff()) {
                jdbc.sql("UPDATE membership SET read_only = false WHERE id = ?").param(member).update();
                activeStaff++;
            }
        }
        jdbc.sql("UPDATE organization SET selection_required = false WHERE id = ?").param(organizationId).update();
    }

    private List<UUID> activeSites(UUID organizationId) {
        return jdbc.sql("SELECT id FROM site WHERE organization_id = ? AND NOT read_only ORDER BY created_at, name").param(organizationId).query(UUID.class).list();
    }

    private List<UUID> activeAdmins(UUID organizationId) {
        return jdbc.sql("SELECT id FROM membership WHERE organization_id = ? AND active AND NOT read_only AND role = 'ORG_ADMIN' ORDER BY created_at")
                .param(organizationId).query(UUID.class).list();
    }

    /** Staff counted against the plan: never the ORG_ADMINs. */
    private List<UUID> activeCountedStaff(UUID organizationId) {
        return new ArrayList<>(jdbc.sql("SELECT id FROM membership WHERE organization_id = ? AND active AND NOT read_only AND role <> 'ORG_ADMIN' ORDER BY created_at")
                .param(organizationId).query(UUID.class).list());
    }

    Org org(UUID organizationId) {
        return platform.run(() -> jdbc.sql("""
                        SELECT id, plan_code, pending_plan_code, pending_plan_from, status, due_date, selection_required
                        FROM organization WHERE id = ?""")
                .param(organizationId)
                .query((rs, i) -> new Org((UUID) rs.getObject(1), rs.getString(2), rs.getString(3), rs.getObject(4, LocalDate.class),
                        rs.getString(5), rs.getObject(6, LocalDate.class), rs.getBoolean(7)))
                .optional().orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND")));
    }

    Plan plan(String code) {
        return platform.run(() -> jdbc.sql("SELECT code, rank, max_sites, max_staff, modules FROM plan WHERE code = ?").param(code)
                .query((rs, i) -> new Plan(rs.getString(1), rs.getInt(2), (Integer) rs.getObject(3), (Integer) rs.getObject(4),
                        Arrays.asList((String[]) rs.getArray(5).getArray())))
                .optional().orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "INVALID")));
    }
}
