package ma.ensa.platformservice;

import com.jayway.jsonpath.JsonPath;
import ma.ensa.platformservice.billing.BillingFixture;
import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextHolder;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Step 2C.3: roles. Invitations create AGENT or MANAGER; an organization always keeps an active ORG_ADMIN. */
class RolesTest extends PlatformIntegrationTest {

    static final List<String> PRO_MODULES = List.of("MANAGER_ROLE", "TICKET_TRANSFER", "BRANDING", "EXPORT", "REMINDERS");

    @Autowired
    JdbcClient jdbc;
    @Autowired
    TransactionTemplate tx;

    final ContextSigner signer = new ContextSigner(KEY, Clock.systemUTC(), Duration.ofSeconds(30));

    RequestPostProcessor as(TenantContext caller) {
        return r -> {
            signer.sign(caller, r.getMethod(), r.getRequestURI()).forEach(r::addHeader);
            return r;
        };
    }

    static TenantContext you(BillingFixture org, List<String> modules) {
        return new TenantContext(org.youSubject, "you@org.test", org.id.toString(), "ACTIVE", "ORG_ADMIN", List.of(), false, modules);
    }

    String invite(BillingFixture org, String role, List<String> modules) throws Exception {
        return mvc.perform(post("/api/platform/staff").with(as(you(org, modules))).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"New\",\"email\":\"" + UUID.randomUUID() + "@roles.test\",\"role\":\"" + role + "\",\"siteIds\":[\"" + org.siteCenter + "\"]}"))
                .andReturn().getResponse().getContentAsString();
    }

    @Test
    void anInvitationCreatesAnAgentOrAManagerOnlyOnProAndMultiSites() throws Exception {
        BillingFixture essentiel = BillingFixture.create("ESSENTIEL", "ACTIVE", null, "2026-12-01");
        assertThat(invite(essentiel, "AGENT", List.of())).contains("\"role\":\"AGENT\"");
        assertThat(invite(essentiel, "MANAGER", List.of())).contains("MODULE_LOCKED");
        assertThat(invite(essentiel, "ORG_ADMIN", List.of())).contains("INVALID");
        BillingFixture pro = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        assertThat(invite(pro, "MANAGER", PRO_MODULES)).contains("\"role\":\"MANAGER\"");
        assertThat(invite(pro, "ORG_ADMIN", PRO_MODULES)).as("an ORG_ADMIN is a promotion, not an invitation").contains("INVALID");
    }

    @Test
    void promotionAndDemotionKeepAnAdmin() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        // promote the agent, then the two other admins may step down
        mvc.perform(put("/api/platform/staff/" + org.agent + "/role").with(as(you(org, PRO_MODULES))).contentType(MediaType.APPLICATION_JSON)
                .content("{\"role\":\"ORG_ADMIN\"}")).andExpect(status().isOk());
        assertThat(org.count("SELECT count(*) FROM membership_site WHERE membership_id = '" + org.agent + "'")).as("an admin is assigned to every site").isEqualTo(2);
        mvc.perform(put("/api/platform/staff/" + org.admin + "/role").with(as(you(org, PRO_MODULES))).contentType(MediaType.APPLICATION_JSON)
                .content("{\"role\":\"MANAGER\",\"siteIds\":[\"" + org.siteMaarif + "\"]}")).andExpect(status().isOk());
        // MANAGER needs the module
        mvc.perform(put("/api/platform/staff/" + org.agent + "/role").with(as(you(org, List.of()))).contentType(MediaType.APPLICATION_JSON)
                .content("{\"role\":\"MANAGER\",\"siteIds\":[\"" + org.siteMaarif + "\"]}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MODULE_LOCKED"));
    }

    @Test
    void theLastOrgAdminCannotBeRemovedDisabledOrDemoted() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        // the second admin, acting alone once "you" is gone
        org.sql("UPDATE membership SET active = false WHERE id = '" + org.you + "'");
        TenantContext other = new TenantContext("subject-" + org.admin, "", org.id.toString(), "ACTIVE", "ORG_ADMIN", List.of(), false, PRO_MODULES);
        // re-enable "you" so there are two, then disable "you" again: fine; now the second admin is the last one
        mvc.perform(put("/api/platform/staff/" + org.admin + "/role").with(as(you(org, PRO_MODULES))).contentType(MediaType.APPLICATION_JSON)
                .content("{\"role\":\"AGENT\",\"siteIds\":[\"" + org.siteCenter + "\"]}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("LAST_ADMIN"));
        mvc.perform(delete("/api/platform/staff/" + org.admin).with(as(you(org, PRO_MODULES))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("LAST_ADMIN"));
        mvc.perform(put("/api/platform/staff/" + org.admin + "/active").with(as(you(org, PRO_MODULES))).contentType(MediaType.APPLICATION_JSON)
                .content("{\"active\":false}")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("LAST_ADMIN"));
        // and the last admin cannot do it to themselves either
        mvc.perform(delete("/api/platform/staff/" + org.admin).with(as(other))).andExpect(status().isForbidden());
        assertThat(org.count("SELECT count(*) FROM membership WHERE organization_id = :org AND role = 'ORG_ADMIN' AND active")).isEqualTo(1);
    }

    @Test
    void theDatabaseItselfKeepsTheLastActiveAdmin() throws Exception {
        BillingFixture org = BillingFixture.bare("PRO");
        TenantContext admin = new TenantContext(org.youSubject, "", org.id.toString(), "ACTIVE", "ORG_ADMIN", List.of(), false);
        for (String sql : List.of("UPDATE membership SET active = false WHERE organization_id = ?::uuid",
                "UPDATE membership SET role = 'AGENT' WHERE organization_id = ?::uuid",
                "DELETE FROM membership WHERE organization_id = ?::uuid")) {
            // one statement, one connection taken with the caller's context (as the services do)
            Throwable refused = catchThrowable(() -> TenantContextHolder.runAs(admin, "",
                    () -> jdbc.sql(sql).param(org.id.toString()).update()));
            assertThat(refused).as(sql).isNotNull();
            assertThat(refused).rootCause().as(sql).hasMessageContaining("at least one active ORG_ADMIN");
        }
        assertThat(org.count("SELECT count(*) FROM membership WHERE organization_id = :org AND role = 'ORG_ADMIN' AND active")).isEqualTo(1);
    }

    @Test
    void removingAMemberDeletesTheirAccountWhenTheyHaveNoOtherOrganization() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        String created = invite(org, "AGENT", PRO_MODULES);
        String id = JsonPath.read(created, "$.member.id");
        String subject = String.valueOf(SignupTest.single("SELECT user_subject FROM membership WHERE id = ?::uuid", id));
        mvc.perform(delete("/api/platform/staff/" + id).with(as(you(org, PRO_MODULES)))).andExpect(status().isOk());
        assertThat(identity.deleted).contains(subject);
        assertThat(org.count("SELECT count(*) FROM audit_log WHERE organization_id = :org AND code = 'STAFF_REMOVED'")).isEqualTo(1);
    }
}
