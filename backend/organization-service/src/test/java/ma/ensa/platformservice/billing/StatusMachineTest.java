package ma.ensa.platformservice.billing;

import ma.ensa.platformservice.PlatformIntegrationTest;
import ma.ensa.platformservice.billing.StatusMachine.Event;
import ma.ensa.platformservice.billing.StatusMachine.Result;
import ma.ensa.platformservice.billing.StatusMachine.State;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Step 2B.4: every transition of the state machine, allowed and forbidden. The expected table is
 * written here again, from the decisions, independently of StatusMachine.ALLOWED.
 */
class StatusMachineTest extends PlatformIntegrationTest {

    /** "EVENT FROM->TO" for every allowed transition. Everything else must be refused. */
    static final Set<String> DECIDED = Set.of(
            // signed webhook PAID -> ACTIVE; after a delay, back to ACTIVE at once - UNPAID only
            "PAYMENT_RECEIVED PENDING_PAYMENT->ACTIVE", "PAYMENT_RECEIVED ACTIVE->ACTIVE", "PAYMENT_RECEIVED PAST_DUE->ACTIVE",
            "PAYMENT_RECEIVED SUSPENDED_UNPAID->ACTIVE",
            // due date D unpaid -> PAST_DUE
            "DUE_DATE_UNPAID ACTIVE->PAST_DUE",
            // D+3 unpaid -> SUSPENDED (UNPAID)
            "GRACE_EXPIRED PAST_DUE->SUSPENDED_UNPAID",
            // a SUPER_ADMIN gives more days
            "GRACE_EXTENDED PAST_DUE->PAST_DUE", "GRACE_EXTENDED SUSPENDED_UNPAID->PAST_DUE",
            // MANUAL suspension by a SUPER_ADMIN, lifted by a SUPER_ADMIN only
            "SUSPEND_MANUAL ACTIVE->SUSPENDED_MANUAL", "SUSPEND_MANUAL PAST_DUE->SUSPENDED_MANUAL", "SUSPEND_MANUAL SUSPENDED_UNPAID->SUSPENDED_MANUAL",
            "LIFT_MANUAL SUSPENDED_MANUAL->ACTIVE", "LIFT_MANUAL SUSPENDED_MANUAL->PAST_DUE", "LIFT_MANUAL SUSPENDED_MANUAL->SUSPENDED_UNPAID",
            // cancellation at the end of the period
            "PERIOD_END_CANCELLATION ACTIVE->CANCELLED", "PERIOD_END_CANCELLATION PAST_DUE->CANCELLED",
            "PERIOD_END_CANCELLATION SUSPENDED_UNPAID->CANCELLED", "PERIOD_END_CANCELLATION SUSPENDED_MANUAL->CANCELLED");

    @Autowired
    StatusMachine machine;

    @Test
    void theTableIsExactlyTheDecidedOne() {
        List<String> allowed = new ArrayList<>();
        for (Event event : Event.values()) {
            for (State from : State.values()) {
                for (State to : State.values()) {
                    if (StatusMachine.allowed(event, from, to)) {
                        allowed.add(event + " " + from + "->" + to);
                    }
                }
            }
        }
        assertThat(allowed).containsExactlyInAnyOrderElementsOf(DECIDED);
        assertThat(Event.values().length * State.values().length * State.values().length - allowed.size()).as("forbidden combinations").isEqualTo(234);
    }

    /** All 252 (event, from, to) combinations against the database: changed, unchanged or refused AND audited. */
    @Test
    void everyTransitionAllowedAndForbiddenOnARealOrganization() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        for (Event event : Event.values()) {
            for (State from : State.values()) {
                for (State to : State.values()) {
                    org.sql("UPDATE organization SET status = '" + from.status() + "', suspension_reason = "
                            + (from.reason() == null ? "NULL" : "'" + from.reason() + "'") + " WHERE id = :org");
                    long refusals = org.count("SELECT count(*) FROM audit_log WHERE organization_id = :org AND code = 'TRANSITION_REFUSED'");
                    long history = org.count("SELECT count(*) FROM status_history WHERE organization_id = :org");
                    Result result = machine.apply(org.id, event, to, "test");
                    String what = event + " " + from + "->" + to;
                    String now = org.status();
                    if (DECIDED.contains(what)) {
                        assertThat(result).as(what).isEqualTo(from == to ? Result.UNCHANGED : Result.CHANGED);
                        assertThat(now).as(what).isEqualTo(to.status() + (to.reason() == null ? "" : "/" + to.reason()));
                        assertThat(org.count("SELECT count(*) FROM status_history WHERE organization_id = :org")).as(what).isEqualTo(history + (from == to ? 0 : 1));
                    } else {
                        assertThat(result).as(what).isEqualTo(Result.REFUSED);
                        assertThat(now).as(what + " leaves the status").isEqualTo(from.status() + (from.reason() == null ? "" : "/" + from.reason()));
                        assertThat(org.count("SELECT count(*) FROM audit_log WHERE organization_id = :org AND code = 'TRANSITION_REFUSED'"))
                                .as(what + " is audited").isEqualTo(refusals + 1);
                    }
                }
            }
        }
        // a refused transition is written with a CODE and the details, never a sentence
        assertThat(org.value("SELECT detail FROM audit_log WHERE organization_id = :org AND code = 'TRANSITION_REFUSED' ORDER BY at DESC, detail LIMIT 1"))
                .asString().matches("[A-Z_]+ [A-Z_]+ -> [A-Z_]+");
    }
}
