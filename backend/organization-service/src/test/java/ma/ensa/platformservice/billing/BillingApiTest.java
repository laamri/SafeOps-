package ma.ensa.platformservice.billing;

import com.jayway.jsonpath.JsonPath;
import ma.ensa.platformservice.PlatformIntegrationTest;
import ma.ensa.platformservice.PlatformTestConfiguration;
import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Step 2B.7: the organization's billing API, as the plan page uses it. */
class BillingApiTest extends PlatformIntegrationTest {

    @Autowired
    DailyJob job;

    final ContextSigner signer = new ContextSigner(KEY, Clock.systemUTC(), Duration.ofSeconds(30));

    RequestPostProcessor as(TenantContext caller) {
        return r -> {
            signer.sign(caller, r.getMethod(), r.getRequestURI()).forEach(r::addHeader);
            return r;
        };
    }

    static TenantContext admin(BillingFixture org, String status) {
        return new TenantContext(org.youSubject, "you@org.test", org.id.toString(), status, "ORG_ADMIN", List.of(org.siteCenter.toString(), org.siteMaarif.toString()), false);
    }

    @Test
    void theNoticeOfEveryMemberComesFromTheServerClock() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        TenantContext agent = new TenantContext("subject-" + org.agent, "", org.id.toString(), "ACTIVE", "AGENT", List.of(org.siteCenter.toString()), false);
        mvc.perform(get("/api/platform/me").with(as(agent))).andExpect(jsonPath("$.billing.notice").value("NONE"));
        PlatformTestConfiguration.CLOCK.setDay("2026-11-29");
        job.run(LocalDate.parse("2026-11-29"), List.of(org.id));
        mvc.perform(get("/api/platform/me").with(as(agent))).andExpect(jsonPath("$.billing.notice").value("DUE_SOON"))
                .andExpect(jsonPath("$.billing.dueDate").value("2026-12-01"));
        PlatformTestConfiguration.CLOCK.setDay("2026-12-01");
        job.run(LocalDate.parse("2026-12-01"), List.of(org.id));
        mvc.perform(get("/api/platform/me").with(as(agent))).andExpect(jsonPath("$.billing.notice").value("PAST_DUE"))
                .andExpect(jsonPath("$.billing.suspendOn").value("2026-12-04"));
    }

    @Test
    void theAdminSeesInvoicesAndPaysEvenWhileSuspended() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        for (String day : List.of("2026-11-29", "2026-12-01", "2026-12-04")) {
            PlatformTestConfiguration.CLOCK.setDay(day);
            job.run(LocalDate.parse(day), List.of(org.id));
        }
        assertThat(org.status()).isEqualTo("SUSPENDED/UNPAID");
        TenantContext suspendedAdmin = admin(org, "SUSPENDED");
        mvc.perform(get("/api/platform/billing").with(as(suspendedAdmin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUSPENDED"))
                .andExpect(jsonPath("$.canPay").value(true))
                .andExpect(jsonPath("$.canChangePlan").value(false))
                .andExpect(jsonPath("$.invoices[0].status").value("OPEN"))
                .andExpect(jsonPath("$.invoices[0].periodStart").value("2026-12-01"));
        // no plan change while suspended
        mvc.perform(post("/api/platform/billing/plan-change").with(as(suspendedAdmin)).contentType(MediaType.APPLICATION_JSON).content("{\"plan\":\"MULTI_SITES\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PLAN_CHANGE_BLOCKED"));
        // paying is allowed (write-exempt), and the signed event reactivates
        String redirect = JsonPath.read(mvc.perform(post("/api/platform/billing/checkout").with(as(suspendedAdmin)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.redirectUrl");
        assertThat(redirect).contains("next=http%3A%2F%2Fapp.test%2Fapp%2Fplan%3Freturn%3Dpayment");
        String session = redirect.replaceAll(".*[?&]session=([^&]+).*", "$1");
        mvc.perform(post("/api/platform/payments/fake/complete").contentType(MediaType.APPLICATION_JSON).content("{\"session\":\"" + session + "\"}"))
                .andExpect(jsonPath("$.outcome").value("APPLIED"));
        assertThat(org.status()).isEqualTo("ACTIVE");
    }

    @Test
    void aManualSuspensionOffersNoPayment() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "SUSPENDED", "MANUAL", "2026-12-01");
        org.openInvoice("MONTHLY", "2026-12-01", "2026-12-31", "2026-12-01");
        mvc.perform(get("/api/platform/billing").with(as(admin(org, "SUSPENDED")))).andExpect(jsonPath("$.canPay").value(false));
        mvc.perform(post("/api/platform/billing/checkout").with(as(admin(org, "SUSPENDED")))).andExpect(status().isConflict());
    }

    @Test
    void previewThenChangeThenCancelAtThePeriodEnd() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        TenantContext admin = admin(org, "ACTIVE");
        mvc.perform(get("/api/platform/billing/plan-change").param("plan", "MULTI_SITES").with(as(admin)))
                .andExpect(jsonPath("$.effective").value("NOW")).andExpect(jsonPath("$.date").value("2026-11-21"));
        mvc.perform(get("/api/platform/billing/plan-change").param("plan", "ESSENTIEL").with(as(admin)))
                .andExpect(jsonPath("$.effective").value("NEXT_DUE_DATE")).andExpect(jsonPath("$.date").value("2026-12-01"));
        mvc.perform(post("/api/platform/billing/plan-change").with(as(admin)).contentType(MediaType.APPLICATION_JSON).content("{\"plan\":\"ESSENTIEL\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/platform/billing").with(as(admin)))
                .andExpect(jsonPath("$.pendingPlan").value("ESSENTIEL")).andExpect(jsonPath("$.pendingFrom").value("2026-12-01"));

        mvc.perform(post("/api/platform/billing/cancellation").with(as(admin)).contentType(MediaType.APPLICATION_JSON).content("{\"cancel\":true}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.cancelAtPeriodEnd").value(true)).andExpect(jsonPath("$.status").value("ACTIVE"));
        PlatformTestConfiguration.CLOCK.setDay("2026-12-01");
        job.run(LocalDate.parse("2026-12-01"), List.of(org.id));
        assertThat(org.status()).isEqualTo("CANCELLED");
    }

    @Test
    void onlyTheOrganizationsAdminReachesItsBilling() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        TenantContext manager = new TenantContext("subject-" + org.manager, "", org.id.toString(), "ACTIVE", "MANAGER", List.of(org.siteCenter.toString()), false);
        mvc.perform(get("/api/platform/billing").with(as(manager))).andExpect(status().isForbidden());
        mvc.perform(post("/api/platform/billing/checkout").with(as(manager))).andExpect(status().isForbidden());
        mvc.perform(post("/api/platform/billing/cancellation").with(as(manager)).contentType(MediaType.APPLICATION_JSON).content("{\"cancel\":true}"))
                .andExpect(status().isForbidden());
    }
}
