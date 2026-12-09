package ma.ensa.platformservice;

import com.jayway.jsonpath.JsonPath;
import ma.ensa.platformservice.billing.BillingFixture;
import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Step 2C.1: the plan limits, from the plan table, at exactly the limit and one above, for each
 * plan, in every path that creates a site or a staff member (site creation, invitation,
 * reactivation). Over the limit: 409 PLAN_LIMIT. The ORG_ADMIN is not counted as staff.
 */
class PlanLimitsTest extends PlatformIntegrationTest {

    final ContextSigner signer = new ContextSigner(KEY, Clock.systemUTC(), Duration.ofSeconds(30));

    RequestPostProcessor as(TenantContext caller) {
        return r -> {
            signer.sign(caller, r.getMethod(), r.getRequestURI()).forEach(r::addHeader);
            return r;
        };
    }

    TenantContext admin(BillingFixture org) {
        return new TenantContext(org.youSubject, "admin@org.test", org.id.toString(), "ACTIVE", "ORG_ADMIN", List.of(), false);
    }

    MvcResult site(BillingFixture org, int n) throws Exception {
        return mvc.perform(post("/api/platform/sites").with(as(admin(org))).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Site " + n + "\",\"city\":\"Fès\",\"address\":\"" + n + " rue\",\"opensAt\":\"08:00\",\"closesAt\":\"17:00\"}")).andReturn();
    }

    MvcResult invite(BillingFixture org, String site) throws Exception {
        return mvc.perform(post("/api/platform/staff").with(as(admin(org))).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Agent\",\"email\":\"" + UUID.randomUUID() + "@limits.test\",\"role\":\"AGENT\",\"siteIds\":[\"" + site + "\"]}")).andReturn();
    }

    static void assertLimit(MvcResult result, String what) throws Exception {
        assertThat(result.getResponse().getStatus()).as(what).isEqualTo(409);
        assertThat(JsonPath.<String>read(result.getResponse().getContentAsString(), "$.code")).as(what).isEqualTo("PLAN_LIMIT");
    }

    /** Creates sites up to {@code maxSites}, then one more; staff up to {@code maxStaff}, then one more. */
    void checkPlan(String plan, int maxSites, int maxStaff, boolean unlimited) throws Exception {
        BillingFixture org = BillingFixture.bare(plan);
        String first = null;
        for (int i = 1; i <= maxSites; i++) {
            MvcResult created = site(org, i);
            assertThat(created.getResponse().getStatus()).as(plan + " site " + i).isEqualTo(201);
            if (first == null) {
                first = JsonPath.read(created.getResponse().getContentAsString(), "$.id");
            }
        }
        if (unlimited) {
            assertThat(site(org, maxSites + 1).getResponse().getStatus()).as(plan + " has no site limit").isEqualTo(201);
        } else {
            assertLimit(site(org, maxSites + 1), plan + " site " + (maxSites + 1));
        }
        List<String> invited = new ArrayList<>();
        for (int i = 1; i <= maxStaff; i++) {
            MvcResult created = invite(org, first);
            assertThat(created.getResponse().getStatus()).as(plan + " staff " + i).isEqualTo(201);
            invited.add(JsonPath.read(created.getResponse().getContentAsString(), "$.member.id"));
        }
        if (unlimited) {
            assertThat(invite(org, first).getResponse().getStatus()).as(plan + " has no staff limit").isEqualTo(201);
            return;
        }
        assertLimit(invite(org, first), plan + " staff " + (maxStaff + 1));
        // reactivation is a path too: deactivate one, take the place, reactivating the first is refused
        mvc.perform(put("/api/platform/staff/" + invited.get(0) + "/active").with(as(admin(org)))
                .contentType(MediaType.APPLICATION_JSON).content("{\"active\":false}"));
        assertThat(invite(org, first).getResponse().getStatus()).as(plan + " a freed place").isEqualTo(201);
        assertLimit(mvc.perform(put("/api/platform/staff/" + invited.get(0) + "/active").with(as(admin(org)))
                .contentType(MediaType.APPLICATION_JSON).content("{\"active\":true}")).andReturn(), plan + " reactivation over the limit");
        // the ORG_ADMIN was never counted: exactly maxStaff active staff besides them
        assertThat(org.count("SELECT count(*) FROM membership WHERE organization_id = :org AND active AND role <> 'ORG_ADMIN'")).isEqualTo(maxStaff);
    }

    @Test
    void essentielOneSiteThreeStaff() throws Exception {
        checkPlan("ESSENTIEL", 1, 3, false);
    }

    @Test
    void proThreeSitesTenStaff() throws Exception {
        checkPlan("PRO", 3, 10, false);
    }

    @Test
    void multiSitesHasNoLimit() throws Exception {
        checkPlan("MULTI_SITES", 5, 12, true);
    }

    @Test
    void theLimitsComeFromThePlanTable() throws Exception {
        assertThat(SignupTest.single("SELECT max_sites || '/' || max_staff FROM plan WHERE code = 'ESSENTIEL'")).isEqualTo("1/3");
        assertThat(SignupTest.single("SELECT max_sites || '/' || max_staff FROM plan WHERE code = 'PRO'")).isEqualTo("3/10");
        assertThat(SignupTest.single("SELECT count(*) FROM plan WHERE code = 'MULTI_SITES' AND max_sites IS NULL AND max_staff IS NULL")).isEqualTo(1L);
    }
}
