package ma.ensa.platformservice;

import com.jayway.jsonpath.JsonPath;
import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.sql.Connection;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Step 2A.6: the whole signup path up to a working organization, plan limits and the last-admin rule. */
class OrganizationTest extends PlatformIntegrationTest {

    final ContextSigner signer = new ContextSigner(KEY, Clock.systemUTC(), Duration.ofSeconds(30));

    RequestPostProcessor as(TenantContext caller) {
        return r -> {
            signer.sign(caller, r.getMethod(), r.getRequestURI()).forEach(r::addHeader);
            return r;
        };
    }

    record Signed(UUID organizationId, String signupId, String token, String subject, String email) {
    }

    Signed signup(String email, String plan) throws Exception {
        MvcResult created = mvc.perform(post("/api/platform/signup").contentType(MediaType.APPLICATION_JSON)
                .content(SignupTest.body(email).replace("\"PRO\"", "\"" + plan + "\""))).andExpect(status().isCreated()).andReturn();
        String json = created.getResponse().getContentAsString();
        return new Signed(UUID.fromString(JsonPath.read(json, "$.organizationId")), JsonPath.read(json, "$.signupId"),
                JsonPath.read(json, "$.signupToken"), identity.subjectsByEmail.get(email.toLowerCase()), email.toLowerCase());
    }

    void verifyEmail(Signed s) throws Exception {
        try (Connection c = PostgresSupport.superuser(); Statement st = c.createStatement()) {
            st.execute("UPDATE membership SET email_verified = true WHERE organization_id = '" + s.organizationId() + "'");
        }
    }

    TenantContext admin(Signed s, List<String> sites) {
        return new TenantContext(s.subject(), s.email(), s.organizationId().toString(), "ACTIVE", "ORG_ADMIN", sites, false);
    }

    static String site(String name) {
        return "{\"name\":\"" + name + "\",\"city\":\"Casablanca\",\"address\":\"12 bd Zerktouni\",\"opensAt\":\"08:30\",\"closesAt\":\"17:00\"}";
    }

    /** Opens the checkout of an unfinished signup, then "pays" on the fake provider's page. */
    String checkout(Signed s) throws Exception {
        String redirect = JsonPath.read(mvc.perform(post("/api/platform/signup/" + s.signupId() + "/checkout").header("X-Signup-Token", s.token()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.redirectUrl");
        assertThat(redirect).startsWith("http://app.test/billing/checkout/fake?session=fake_cs_");
        return redirect.replaceAll(".*[?&]session=([^&]+).*", "$1");
    }

    @Test
    void paymentNeedsAVerifiedEmailThenActivatesTheOrganization() throws Exception {
        Signed s = signup("pay@example.com", "PRO");
        mvc.perform(post("/api/platform/signup/" + s.signupId() + "/checkout").header("X-Signup-Token", s.token()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EMAIL_NOT_VERIFIED"));
        verifyEmail(s);
        String session = checkout(s);
        // coming back from the payment page changes nothing: only the signed event does
        mvc.perform(get("/api/platform/signup/" + s.signupId()).header("X-Signup-Token", s.token()))
                .andExpect(jsonPath("$.status").value("PENDING_PAYMENT"));
        mvc.perform(post("/api/platform/payments/fake/complete").contentType(MediaType.APPLICATION_JSON).content("{\"session\":\"" + session + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("APPLIED"));
        mvc.perform(get("/api/platform/signup/" + s.signupId()).header("X-Signup-Token", s.token()))
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        assertThat(SignupTest.count("SELECT count(*) FROM organization WHERE id = ? AND status = 'ACTIVE' AND due_date = DATE '2026-12-01'", s.organizationId())).isEqualTo(1);
        assertThat(SignupTest.count("SELECT count(*) FROM invoice WHERE organization_id = ? AND kind = 'FIRST_MONTH' AND status = 'PAID'", s.organizationId())).isEqualTo(1);
        assertThat(SignupTest.count("SELECT count(*) FROM audit_log WHERE organization_id = ? AND code IN ('PAYMENT_RECEIVED', 'STATUS_CHANGED')", s.organizationId())).isEqualTo(2);
        mvc.perform(post("/api/platform/signup/" + s.signupId() + "/checkout").header("X-Signup-Token", s.token()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NOT_PENDING_PAYMENT"));
    }

    @Test
    void theFirstAdminBuildsTheOrganization() throws Exception {
        Signed s = signup("builder@example.com", "PRO");
        TenantContext admin = admin(s, List.of());
        mvc.perform(get("/api/platform/me").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.org.name").value("Clinique Test"))
                .andExpect(jsonPath("$.plan.code").value("PRO"))
                .andExpect(jsonPath("$.user.role").value("ORG_ADMIN"))
                .andExpect(jsonPath("$.user.initials").value("AT"));

        String created = mvc.perform(post("/api/platform/sites").contentType(MediaType.APPLICATION_JSON).content(site("Clinique Maarif")).with(as(admin)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.shortName").value("CM")).andExpect(jsonPath("$.opensAt").value("08:30"))
                .andReturn().getResponse().getContentAsString();
        String siteId = JsonPath.read(created, "$.id");
        // the admin is assigned to the new site explicitly
        assertThat(SignupTest.count("SELECT count(*) FROM membership_site WHERE site_id = ?::uuid", siteId)).isEqualTo(1);

        String invited = mvc.perform(post("/api/platform/staff").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Karim Agent\",\"email\":\"Karim@Example.com\",\"role\":\"AGENT\",\"siteIds\":[\"" + siteId + "\"]}")
                        .with(as(admin(s, List.of(siteId)))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.member.email").value("karim@example.com"))
                .andExpect(jsonPath("$.member.siteIds[0]").value(siteId))
                .andExpect(jsonPath("$.temporaryPassword").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        assertThat(identity.subjectsByEmail).containsKey("karim@example.com");
        // the temporary password is never stored by the platform
        assertThat(SignupTest.count("SELECT count(*) FROM audit_log WHERE detail LIKE ?", "%" + JsonPath.read(invited, "$.temporaryPassword") + "%")).isZero();

        mvc.perform(get("/api/platform/staff").with(as(admin(s, List.of(siteId))))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2)).andExpect(jsonPath("$[0].you").value(true));
        mvc.perform(post("/api/platform/staff").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Twice\",\"email\":\"karim@example.com\",\"role\":\"AGENT\",\"siteIds\":[\"" + siteId + "\"]}")
                        .with(as(admin(s, List.of(siteId)))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EMAIL_TAKEN"));
    }

    @Test
    void planLimitsAndModulesAreEnforced() throws Exception {
        Signed s = signup("essentiel@example.com", "ESSENTIEL");
        TenantContext admin = admin(s, List.of());
        String first = mvc.perform(post("/api/platform/sites").contentType(MediaType.APPLICATION_JSON).content(site("Seul site")).with(as(admin)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String siteId = JsonPath.read(first, "$.id");
        // ESSENTIEL: 1 site, no MANAGER role, no branding
        mvc.perform(post("/api/platform/sites").contentType(MediaType.APPLICATION_JSON).content(site("Second")).with(as(admin)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PLAN_LIMIT"));
        mvc.perform(post("/api/platform/staff").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"M\",\"email\":\"m@example.com\",\"role\":\"MANAGER\",\"siteIds\":[\"" + siteId + "\"]}").with(as(admin)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MODULE_LOCKED"));
        mvc.perform(put("/api/platform/sites/" + siteId).contentType(MediaType.APPLICATION_JSON)
                        .content(site("Seul site").replace("}", ",\"color\":\"#ff0000\"}")).with(as(admin)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MODULE_LOCKED"));
        // 3 staff at most, the ORG_ADMIN not counted
        for (int i = 0; i < 3; i++) {
            mvc.perform(post("/api/platform/staff").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\":\"A" + i + "\",\"email\":\"a" + i + "@essentiel.test\",\"role\":\"AGENT\",\"siteIds\":[\"" + siteId + "\"]}").with(as(admin)))
                    .andExpect(status().isCreated());
        }
        mvc.perform(post("/api/platform/staff").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"A4\",\"email\":\"a4@essentiel.test\",\"role\":\"AGENT\",\"siteIds\":[\"" + siteId + "\"]}").with(as(admin)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PLAN_LIMIT"));
    }

    @Test
    void anOrganizationAlwaysKeepsOneActiveAdmin() throws Exception {
        Signed s = signup("lastadmin@example.com", "PRO");
        TenantContext admin = admin(s, List.of());
        // an ORG_ADMIN is a promotion: invite an agent on a first site, then promote
        String site = JsonPath.read(mvc.perform(post("/api/platform/sites").contentType(MediaType.APPLICATION_JSON).content(site("Accueil")).with(as(admin)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        String invited = mvc.perform(post("/api/platform/staff").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Second Admin\",\"email\":\"second.admin@example.com\",\"role\":\"AGENT\",\"siteIds\":[\"" + site + "\"]}").with(as(admin)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String second = JsonPath.read(invited, "$.member.id");
        mvc.perform(put("/api/platform/staff/" + second + "/role").contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"ORG_ADMIN\"}").with(as(admin)))
                .andExpect(status().isOk());
        String self = JsonPath.read(mvc.perform(get("/api/platform/staff").with(as(admin))).andReturn().getResponse().getContentAsString(), "$[0].id");

        mvc.perform(put("/api/platform/staff/" + self + "/active").contentType(MediaType.APPLICATION_JSON).content("{\"active\":false}").with(as(admin)))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/platform/staff/" + second + "/active").contentType(MediaType.APPLICATION_JSON).content("{\"active\":false}").with(as(admin)))
                .andExpect(status().isOk());
        // the second admin, now alone with the first one deactivated by hand, cannot remove the last one
        try (Connection c = PostgresSupport.superuser(); Statement st = c.createStatement()) {
            st.execute("UPDATE membership SET active = (id = '" + second + "') WHERE organization_id = '" + s.organizationId() + "'");
        }
        String secondSubject = identity.subjectsByEmail.get("second.admin@example.com");
        TenantContext other = new TenantContext(secondSubject, "second.admin@example.com", s.organizationId().toString(), "ACTIVE", "ORG_ADMIN", List.of(), false);
        mvc.perform(put("/api/platform/staff/" + self + "/active").contentType(MediaType.APPLICATION_JSON).content("{\"active\":true}").with(as(other)))
                .andExpect(status().isOk());
        mvc.perform(put("/api/platform/staff/" + second + "/active").contentType(MediaType.APPLICATION_JSON).content("{\"active\":false}").with(as(admin)))
                .andExpect(status().isOk());
        mvc.perform(put("/api/platform/staff/" + self + "/active").contentType(MediaType.APPLICATION_JSON).content("{\"active\":false}").with(as(other)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("LAST_ADMIN"));
    }

    @Test
    void anUnpaidOrganizationCannotBeChangedYet() throws Exception {
        Signed s = signup("unpaid@example.com", "PRO");
        TenantContext pending = new TenantContext(s.subject(), s.email(), s.organizationId().toString(), "PENDING_PAYMENT", "ORG_ADMIN", List.of(), false);
        mvc.perform(post("/api/platform/sites").contentType(MediaType.APPLICATION_JSON).content(site("Trop tôt")).with(as(pending)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/platform/me").with(as(pending))).andExpect(status().isOk()).andExpect(jsonPath("$.org.status").value("PENDING_PAYMENT"));
        assertThat(SignupTest.count("SELECT count(*) FROM site WHERE organization_id = ?", s.organizationId())).isZero();
    }
}
