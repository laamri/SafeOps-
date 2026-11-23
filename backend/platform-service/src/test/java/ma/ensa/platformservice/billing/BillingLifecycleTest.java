package ma.ensa.platformservice.billing;

import com.jayway.jsonpath.JsonPath;
import ma.ensa.platformservice.PlatformIntegrationTest;
import ma.ensa.platformservice.PlatformTestConfiguration;
import ma.ensa.platformservice.SignupTest;
import ma.ensa.platformservice.billing.StatusMachine.Event;
import ma.ensa.platformservice.billing.StatusMachine.State;
import ma.ensa.platformservice.billing.provider.FakePaymentProvider;
import ma.ensa.platformservice.billing.provider.PaymentProvider;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Step 2B.4: the daily job, the payment, the notifications, with a fixed Clock moved day by day
 * (Africa/Casablanca). Due date D = 2026-12-01 unless said otherwise.
 */
class BillingLifecycleTest extends PlatformIntegrationTest {

    @Autowired
    DailyJob job;
    @Autowired
    Payments payments;
    @Autowired
    WebhookService webhooks;
    @Autowired
    PaymentProvider provider;
    @Autowired
    StatusMachine machine;

    void day(String day, BillingFixture org) {
        PlatformTestConfiguration.CLOCK.setDay(day);
        job.run(LocalDate.parse(day), List.of(org.id));
    }

    long mails(BillingFixture org, String subject) throws Exception {
        return org.count("SELECT count(*) FROM email_outbox WHERE organization_id = :org AND subject = '" + subject.replace("'", "''") + "'");
    }

    /** Pays everything open, through the fake provider's signed event (the webhook path). */
    String pay(BillingFixture org, String day) {
        PlatformTestConfiguration.CLOCK.setDay(day);
        UUID payment = payments.startCheckout(org.id, "test", "http://app.test/ok", "http://app.test/ko").paymentId();
        String session = String.valueOf(platformValue("SELECT provider_ref FROM payment WHERE id = '" + payment + "'"));
        FakePaymentProvider.SignedEvent event = ((FakePaymentProvider) provider).completedEvent(session, payment);
        return webhooks.handle(event.body(), event.signature()).name();
    }

    static Object platformValue(String sql) {
        try {
            return SignupTest.single(sql);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- dates

    @Test
    void fromTheWarningToTheSuspensionDayByDay() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        // nobody is warned 3 days before
        day("2026-11-28", org);
        assertThat(org.count("SELECT count(*) FROM invoice WHERE organization_id = :org")).isZero();
        assertThat(mails(org, "Votre prochaine échéance Tiko")).isZero();
        // D-2: December's invoice and the warning, to each active admin (2)
        day("2026-11-29", org);
        assertThat(org.count("SELECT count(*) FROM invoice WHERE organization_id = :org AND kind = 'MONTHLY' AND period_start = DATE '2026-12-01' AND period_end = DATE '2026-12-31' AND status = 'OPEN'")).isEqualTo(1);
        assertThat(mails(org, "Votre prochaine échéance Tiko")).isEqualTo(2);
        assertThat(org.status()).isEqualTo("ACTIVE");
        // the same day again: nothing twice
        day("2026-11-29", org);
        assertThat(org.count("SELECT count(*) FROM invoice WHERE organization_id = :org")).isEqualTo(1);
        assertThat(mails(org, "Votre prochaine échéance Tiko")).isEqualTo(2);
        // D: PAST_DUE (full access, banner) and its e-mail
        day("2026-12-01", org);
        assertThat(org.status()).isEqualTo("PAST_DUE");
        assertThat(mails(org, "Paiement en attente")).isEqualTo(2);
        // D+1, D+2: still the grace days
        day("2026-12-02", org);
        assertThat(org.status()).isEqualTo("PAST_DUE");
        day("2026-12-03", org);
        assertThat(org.status()).isEqualTo("PAST_DUE");
        // D+3: suspended for non-payment
        day("2026-12-04", org);
        assertThat(org.status()).isEqualTo("SUSPENDED/UNPAID");
        assertThat(mails(org, "Accès suspendu")).isEqualTo(2);
        day("2026-12-04", org);
        assertThat(mails(org, "Accès suspendu")).isEqualTo(2);
        assertThat(org.count("SELECT count(*) FROM status_history WHERE organization_id = :org")).isEqualTo(2);
    }

    @Test
    void aPaymentAfterTheDelayReactivatesAnUnpaidSuspensionAtOnce() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        day("2026-11-29", org);
        day("2026-12-01", org);
        day("2026-12-04", org);
        assertThat(org.status()).isEqualTo("SUSPENDED/UNPAID");
        assertThat(pay(org, "2026-12-05")).isEqualTo("APPLIED");
        assertThat(org.status()).isEqualTo("ACTIVE");
        assertThat(org.value("SELECT due_date FROM organization WHERE id = :org")).isEqualTo(java.sql.Date.valueOf("2027-01-01"));
        assertThat(mails(org, "Accès rétabli")).isEqualTo(2);
        // the next days change nothing until January's D-2
        day("2026-12-20", org);
        assertThat(org.status()).isEqualTo("ACTIVE");
    }

    @Test
    void aManualSuspensionSurvivesAPaymentAndOnlyALiftEndsIt() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        day("2026-11-29", org);
        day("2026-12-01", org);
        assertThat(machine.apply(org.id, Event.SUSPEND_MANUAL, State.SUSPENDED_MANUAL, "Super admin")).isEqualTo(StatusMachine.Result.CHANGED);
        assertThat(pay(org, "2026-12-02")).isEqualTo("APPLIED");
        assertThat(org.status()).as("the payment is recorded, the manual suspension stays").isEqualTo("SUSPENDED/MANUAL");
        assertThat(org.value("SELECT status FROM invoice WHERE organization_id = :org AND kind = 'MONTHLY'")).isEqualTo("PAID");
        assertThat(org.count("SELECT count(*) FROM audit_log WHERE organization_id = :org AND code = 'TRANSITION_REFUSED' AND detail = 'PAYMENT_RECEIVED SUSPENDED_MANUAL -> ACTIVE'")).isEqualTo(1);
        // the daily job does not touch it either
        day("2026-12-10", org);
        assertThat(org.status()).isEqualTo("SUSPENDED/MANUAL");
        assertThat(machine.apply(org.id, Event.LIFT_MANUAL, State.ACTIVE, "Super admin")).isEqualTo(StatusMachine.Result.CHANGED);
        assertThat(org.status()).isEqualTo("ACTIVE");
    }

    @Test
    void anUnpaidSuspensionDoesNotBecomeManualByItselfAndAPaymentNeverLiftsManual() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "SUSPENDED", "MANUAL", "2026-12-01");
        org.openInvoice("MONTHLY", "2026-12-01", "2026-12-31", "2026-12-01");
        assertThat(pay(org, "2026-12-15")).isEqualTo("APPLIED");
        assertThat(org.status()).isEqualTo("SUSPENDED/MANUAL");
    }

    @Test
    void cancellationAtThePeriodEndThenPurgeAfterTheDelay() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        org.sql("UPDATE subscription SET cancel_at_period_end = true WHERE organization_id = :org");
        org.openInvoice("UPGRADE", "2026-11-20", "2026-11-30", "2026-12-01");
        day("2026-11-29", org);
        assertThat(org.count("SELECT count(*) FROM invoice WHERE organization_id = :org AND kind = 'MONTHLY'")).as("no next month").isZero();
        assertThat(mails(org, "Votre prochaine échéance Tiko")).isZero();
        day("2026-12-01", org);
        assertThat(org.status()).isEqualTo("CANCELLED");
        assertThat(org.value("SELECT cancelled_on FROM subscription WHERE organization_id = :org")).isEqualTo(java.sql.Date.valueOf("2026-12-01"));
        assertThat(mails(org, "Abonnement résilié")).isEqualTo(2);
        // 89 days later: still there
        day("2027-02-28", org);
        assertThat(org.count("SELECT count(*) FROM site WHERE organization_id = :org")).isEqualTo(2);
        // 90 days: purged; invoices, payments, history and audit kept for accounting
        day("2027-03-01", org);
        assertThat(org.count("SELECT count(*) FROM site WHERE organization_id = :org")).isZero();
        assertThat(org.count("SELECT count(*) FROM membership WHERE organization_id = :org")).isZero();
        assertThat(org.count("SELECT count(*) FROM invoice WHERE organization_id = :org")).isEqualTo(1);
        assertThat(org.count("SELECT count(*) FROM status_history WHERE organization_id = :org")).isEqualTo(1);
        assertThat(org.value("SELECT name FROM organization WHERE id = :org")).isEqualTo("Organisation supprimée");
        // the other services are asked through the broker (an event in the purge's transaction)
        assertThat(org.count("SELECT count(*) FROM event_outbox WHERE organization_id = :org AND type = 'OrganizationPurgeRequested'")).isEqualTo(1);
        assertThat(identity.deleted).contains(org.youSubject);
    }

    @Test
    void aCancelledOrganizationCannotBeSuspendedAndTheRefusalIsAudited() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "CANCELLED", null, "2026-12-01");
        assertThat(machine.apply(org.id, Event.SUSPEND_MANUAL, State.SUSPENDED_MANUAL, "Super admin")).isEqualTo(StatusMachine.Result.REFUSED);
        assertThat(org.value("SELECT detail FROM audit_log WHERE organization_id = :org AND code = 'TRANSITION_REFUSED'"))
                .isEqualTo("SUSPEND_MANUAL CANCELLED -> SUSPENDED_MANUAL");
    }

    // ---------------------------------------------------------------- month end and February

    /** Signs up on {@code day} and returns the first invoice's period and amount days. */
    Object[] signupOn(String day, String email) throws Exception {
        PlatformTestConfiguration.CLOCK.setDay(day);
        String created = mvc.perform(post("/api/platform/signup").contentType(MediaType.APPLICATION_JSON).content(SignupTest.body(email)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID organizationId = UUID.fromString(JsonPath.read(created, "$.organizationId"));
        return new Object[]{organizationId,
                SignupTest.single("SELECT period_start FROM invoice WHERE organization_id = ? AND kind = 'FIRST_MONTH'", organizationId),
                SignupTest.single("SELECT period_end FROM invoice WHERE organization_id = ? AND kind = 'FIRST_MONTH'", organizationId)};
    }

    @Test
    void theMonthEndAndFebruary() throws Exception {
        assertThat(BillingCalendar.remainingDays(LocalDate.parse("2027-01-31"))).isEqualTo(1);
        assertThat(BillingCalendar.prorata(31000, LocalDate.parse("2027-01-31"))).isEqualTo(1000);
        assertThat(BillingCalendar.remainingDays(LocalDate.parse("2027-02-15"))).isEqualTo(14);
        assertThat(BillingCalendar.prorata(28000, LocalDate.parse("2027-02-15"))).isEqualTo(14000);
        assertThat(BillingCalendar.remainingDays(LocalDate.parse("2028-02-28"))).as("leap year").isEqualTo(2);
        assertThat(BillingCalendar.prorata(29000, LocalDate.parse("2028-02-28"))).isEqualTo(2000);

        Object[] lastDay = signupOn("2027-01-31", "monthend@example.com");
        assertThat(lastDay[1]).isEqualTo(java.sql.Date.valueOf("2027-01-31"));
        assertThat(lastDay[2]).isEqualTo(java.sql.Date.valueOf("2027-01-31"));
        Object[] february = signupOn("2027-02-15", "february@example.com");
        assertThat(february[2]).isEqualTo(java.sql.Date.valueOf("2027-02-28"));

        // due date March 1: D-2 is February 27 (28-day February)
        BillingFixture org = BillingFixture.create("PRO", "ACTIVE", null, "2027-03-01");
        day("2027-02-26", org);
        assertThat(org.count("SELECT count(*) FROM invoice WHERE organization_id = :org")).isZero();
        day("2027-02-27", org);
        assertThat(org.count("SELECT count(*) FROM invoice WHERE organization_id = :org AND period_start = DATE '2027-03-01' AND period_end = DATE '2027-03-31'")).isEqualTo(1);
        // due date February 1: suspended on February 4
        BillingFixture feb = BillingFixture.create("PRO", "ACTIVE", null, "2027-02-01");
        day("2027-01-30", feb);
        day("2027-02-01", feb);
        day("2027-02-03", feb);
        assertThat(feb.status()).isEqualTo("PAST_DUE");
        day("2027-02-04", feb);
        assertThat(feb.status()).isEqualTo("SUSPENDED/UNPAID");
    }

    @Test
    void theMidnightOfCasablancaIsTheDayNotUtc() throws Exception {
        // 2026-11-30 23:30 UTC is already December 1 in Casablanca (UTC+1) or still November 30 (UTC+0):
        // the job uses the Casablanca date of the injected Clock, whatever the machine's zone
        PlatformTestConfiguration.CLOCK.set(java.time.Instant.parse("2026-12-01T00:30:00Z"));
        BillingCalendar calendar = new BillingCalendar(PlatformTestConfiguration.CLOCK,
                new ma.ensa.platformservice.config.PlatformProperties(null, "", null, null, null));
        assertThat(calendar.today()).isEqualTo(LocalDate.ofInstant(java.time.Instant.parse("2026-12-01T00:30:00Z"), java.time.ZoneId.of("Africa/Casablanca")));
    }
}
