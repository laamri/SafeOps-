package ma.ensa.platformservice.billing;

import ma.ensa.platformservice.PlatformIntegrationTest;
import ma.ensa.platformservice.PlatformTestConfiguration;
import ma.ensa.platformservice.billing.provider.FakePaymentProvider;
import ma.ensa.platformservice.billing.provider.PaymentProvider;
import ma.ensa.platformservice.web.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * Step 2B.4: the plan-change rules, ported from the prototype. Each test mirrors one of
 * frontend/src/api-memory.test.ts (the specification): same scenario, same expectations.
 * The example organization: PRO, 2 sites (centre, maarif), 4 active staff, due 2026-12-01, today 2026-11-21.
 */
class PlanChangesTest extends PlatformIntegrationTest {

    @Autowired
    PlanChanges plans;
    @Autowired
    DailyJob job;
    @Autowired
    Payments payments;
    @Autowired
    WebhookService webhooks;
    @Autowired
    PaymentProvider provider;

    BillingFixture example() throws Exception {
        return BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
    }

    void runJob(BillingFixture org, String day) {
        PlatformTestConfiguration.CLOCK.setDay(day);
        job.run(LocalDate.parse(day), List.of(org.id));
    }

    void pay(BillingFixture org, String day) {
        PlatformTestConfiguration.CLOCK.setDay(day);
        UUID payment = payments.startCheckout(org.id, "test", "http://app.test/ok", "http://app.test/ko").paymentId();
        String session = String.valueOf(BillingLifecycleTest.platformValue("SELECT provider_ref FROM payment WHERE id = '" + payment + "'"));
        FakePaymentProvider.SignedEvent event = ((FakePaymentProvider) provider).completedEvent(session, payment);
        webhooks.handle(event.body(), event.signature());
    }

    String code(Runnable call) {
        return catchThrowableOfType(ApiException.class, call::run).code();
    }

    List<UUID> readOnlySites(BillingFixture org) throws Exception {
        Object ids = org.value("SELECT string_agg(id::text, ',' ORDER BY id) FROM site WHERE organization_id = :org AND read_only");
        return ids == null ? List.of() : java.util.Arrays.stream(ids.toString().split(",")).map(UUID::fromString).toList();
    }

    long activeStaff(BillingFixture org) throws Exception {
        return org.count("SELECT count(*) FROM membership WHERE organization_id = :org AND active AND NOT read_only");
    }

    // ---------------------------------------------------------------- scheduled downgrade

    @Test
    void waitsForTheDueDateThenTheDailyJobAppliesItBeforeCheckingPayment() throws Exception {
        BillingFixture org = example();
        PlanChanges.Change change = plans.change(org.id, "ESSENTIEL", "admin");
        assertThat(change.effective()).isEqualTo("NEXT_DUE_DATE");
        assertThat(change.date()).isEqualTo(LocalDate.parse("2026-12-01"));
        assertThat(org.value("SELECT plan_code FROM organization WHERE id = :org")).isEqualTo("PRO");

        runJob(org, "2026-11-21");
        assertThat(org.value("SELECT plan_code FROM organization WHERE id = :org")).isEqualTo("PRO");

        runJob(org, "2026-11-29"); // D-2: December's invoice is issued at the plan it will be for
        assertThat(org.value("SELECT plan_code FROM invoice WHERE organization_id = :org AND kind = 'MONTHLY'")).isEqualTo("ESSENTIEL");
        runJob(org, "2026-12-01");
        assertThat(org.value("SELECT plan_code FROM organization WHERE id = :org")).isEqualTo("ESSENTIEL");
        assertThat(org.value("SELECT pending_plan_code FROM organization WHERE id = :org")).isNull();
        assertThat(org.status()).as("not paid: the late status comes after the plan change").isEqualTo("PAST_DUE");
        assertThat(org.value("SELECT selection_required FROM organization WHERE id = :org")).isEqualTo(true);
    }

    @Test
    void overTheNewLimitsKeepsADefaultSelectionMakesTheRestReadOnlyAndDeletesNothing() throws Exception {
        BillingFixture org = example();
        UUID[] extra = org.addAgents(2); // 4 staff counted (manager, agent, 2 more) + 2 ORG_ADMINs not counted
        plans.change(org.id, "ESSENTIEL", "admin");
        runJob(org, "2026-12-01");
        assertThat(org.count("SELECT count(*) FROM site WHERE organization_id = :org")).isEqualTo(2);        // nothing deleted
        assertThat(readOnlySites(org)).containsExactly(org.siteMaarif);                                     // Essentiel: 1 site, the oldest stays
        assertThat(org.count("SELECT count(*) FROM membership WHERE organization_id = :org")).isEqualTo(6);  // nothing deleted
        assertThat(activeStaff(org)).isEqualTo(5);                                                           // 2 admins + Essentiel's 3 staff
        assertThat(org.value("SELECT read_only FROM membership WHERE id = '" + extra[1] + "'")).as("the newest staff").isEqualTo(true);
        assertThat(org.value("SELECT read_only FROM membership WHERE id = '" + org.you + "'")).isEqualTo(false);
        assertThat(org.value("SELECT read_only FROM membership WHERE id = '" + org.admin + "'")).as("admins are not counted").isEqualTo(false);
    }

    @Test
    void letsTheAdminChooseWithinTheLimitsAndKeepsTheAdminActive() throws Exception {
        BillingFixture org = example();
        UUID[] extra = org.addAgents(2);
        plans.change(org.id, "ESSENTIEL", "admin");
        runJob(org, "2026-12-01");
        assertThat(code(() -> plans.confirm(org.id, org.youSubject, List.of(org.siteCenter, org.siteMaarif), List.of(org.you), "admin"))).isEqualTo("PLAN_LIMIT");
        // 4 counted staff for 3 places (the 2 admins do not count)
        assertThat(code(() -> plans.confirm(org.id, org.youSubject, List.of(org.siteMaarif), List.of(org.you, org.admin, org.manager, org.agent, extra[0], extra[1]), "admin"))).isEqualTo("PLAN_LIMIT");
        assertThat(code(() -> plans.confirm(org.id, org.youSubject, List.of(org.siteMaarif), List.of(org.admin), "admin"))).as("you must stay active").isEqualTo("INVALID");

        PlanChanges.Choice choice = plans.confirm(org.id, org.youSubject, List.of(org.siteMaarif), List.of(org.you, org.manager, org.agent), "admin");
        assertThat(choice.required()).isFalse();
        assertThat(readOnlySites(org)).containsExactly(org.siteCenter);
        assertThat(org.value("SELECT read_only FROM membership WHERE id = '" + org.admin + "'")).isEqualTo(true);
        assertThat(org.value("SELECT selection_required FROM organization WHERE id = :org")).isEqualTo(false);
    }

    @Test
    void isAppliedWhenThePaymentIsConfirmedOnOrAfterTheDueDate() throws Exception {
        BillingFixture org = example();
        plans.change(org.id, "ESSENTIEL", "admin");
        org.sql("UPDATE organization SET status = 'PAST_DUE' WHERE id = :org");
        org.openInvoice("MONTHLY", "2026-12-01", "2026-12-31", "2026-12-01");
        assertThat(org.value("SELECT plan_code FROM organization WHERE id = :org")).isEqualTo("PRO");

        pay(org, "2026-12-01"); // the signed webhook arrives
        assertThat(org.status()).isEqualTo("ACTIVE");
        assertThat(org.value("SELECT plan_code FROM organization WHERE id = :org")).isEqualTo("ESSENTIEL");
        assertThat(org.value("SELECT due_date FROM organization WHERE id = :org")).isEqualTo(java.sql.Date.valueOf("2027-01-01"));
        assertThat(org.value("SELECT selection_required FROM organization WHERE id = :org")).isEqualTo(true);
    }

    @Test
    void isNotAppliedByAPaymentMadeBeforeTheDueDate() throws Exception {
        BillingFixture org = example();
        plans.change(org.id, "ESSENTIEL", "admin");
        org.sql("UPDATE organization SET status = 'PAST_DUE' WHERE id = :org");
        org.openInvoice("FIRST_MONTH", "2026-11-01", "2026-11-30", "2026-11-21");
        pay(org, "2026-11-25");
        assertThat(org.status()).isEqualTo("ACTIVE");
        assertThat(org.value("SELECT plan_code FROM organization WHERE id = :org")).isEqualTo("PRO");
        assertThat(org.value("SELECT pending_plan_code FROM organization WHERE id = :org")).isEqualTo("ESSENTIEL");
    }

    @Test
    void anUpgradeBringsReadOnlySitesAndStaffBack() throws Exception {
        BillingFixture org = example();
        plans.change(org.id, "ESSENTIEL", "admin");
        runJob(org, "2026-12-01");
        org.sql("UPDATE organization SET status = 'ACTIVE' WHERE id = :org");
        PlanChanges.Change upgrade = plans.change(org.id, "PRO", "admin");
        assertThat(upgrade.effective()).isEqualTo("NOW");
        assertThat(readOnlySites(org)).isEmpty();
        assertThat(activeStaff(org)).isEqualTo(4);
        assertThat(org.value("SELECT selection_required FROM organization WHERE id = :org")).isEqualTo(false);
        // the difference for the rest of the month is invoiced (prices not decided: amount to be confirmed)
        assertThat(org.count("SELECT count(*) FROM invoice WHERE organization_id = :org AND kind = 'UPGRADE' AND status = 'OPEN'")).isEqualTo(1);
    }

    // ---------------------------------------------------------------- no plan change while PAST_DUE or SUSPENDED

    @Test
    void refusesUpgradesAndDowngradesWhileLateOrSuspended() throws Exception {
        BillingFixture org = example();
        org.sql("UPDATE organization SET status = 'PAST_DUE' WHERE id = :org");
        assertThat(code(() -> plans.change(org.id, "MULTI_SITES", "admin"))).isEqualTo("PLAN_CHANGE_BLOCKED");
        assertThat(code(() -> plans.change(org.id, "ESSENTIEL", "admin"))).isEqualTo("PLAN_CHANGE_BLOCKED");
        assertThat(code(() -> plans.preview(org.id, "MULTI_SITES"))).isEqualTo("PLAN_CHANGE_BLOCKED");
        org.sql("UPDATE organization SET status = 'SUSPENDED', suspension_reason = 'UNPAID' WHERE id = :org");
        assertThat(code(() -> plans.change(org.id, "MULTI_SITES", "admin"))).isEqualTo("PLAN_CHANGE_BLOCKED");
        assertThat(org.value("SELECT plan_code FROM organization WHERE id = :org")).isEqualTo("PRO");
    }

    @Test
    void keepsAScheduledDowngradeWaitingWhileTheOrganizationIsLateOrSuspended() throws Exception {
        BillingFixture org = example();
        plans.change(org.id, "ESSENTIEL", "admin");
        org.sql("UPDATE organization SET status = 'PAST_DUE' WHERE id = :org");
        org.openInvoice("MONTHLY", "2026-12-01", "2026-12-31", "2026-12-01");
        runJob(org, "2026-12-04");
        assertThat(org.status()).isEqualTo("SUSPENDED/UNPAID");
        assertThat(org.value("SELECT plan_code FROM organization WHERE id = :org")).isEqualTo("PRO");
        assertThat(org.value("SELECT pending_plan_code FROM organization WHERE id = :org")).isEqualTo("ESSENTIEL");
    }

    @Test
    void theUpgradePreviewChargesTheDifferenceProRata() throws Exception {
        BillingFixture org = example();
        assertThat(plans.preview(org.id, "MULTI_SITES").effective()).isEqualTo("NOW");
        assertThat(plans.preview(org.id, "MULTI_SITES").amountMinor()).as("prices not decided").isNull();
        // with prices: from 21 to 30 November, 10 days of 30, of the difference
        assertThat(BillingCalendar.prorata(99900 - 49900, LocalDate.parse("2026-11-21"))).isEqualTo(16667);
        assertThat(plans.preview(org.id, "ESSENTIEL").effective()).isEqualTo("NEXT_DUE_DATE");
    }
}
