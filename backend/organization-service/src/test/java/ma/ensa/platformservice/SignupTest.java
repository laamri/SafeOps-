package ma.ensa.platformservice;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Step 2A.2: signup creates an organization (PENDING_PAYMENT) and its first ORG_ADMIN; e-mail verification. */
public class SignupTest extends PlatformIntegrationTest {

    static final String PASSWORD = "a-secret-Passw0rd";

    public static String body(String email) {
        return """
                {"organizationName":"Clinique Test","type":"clinic","plan":"PRO",
                 "adminName":"Admin Test","email":"%s","password":"%s"}""".formatted(email, PASSWORD);
    }

    MvcResult signup(String email) throws Exception {
        return mvc.perform(post("/api/platform/signup").contentType(MediaType.APPLICATION_JSON).content(body(email)))
                .andExpect(status().isCreated()).andReturn();
    }

    static String json(MvcResult result, String path) throws Exception {
        return JsonPath.read(result.getResponse().getContentAsString(), path).toString();
    }

    /** The first column of the first row, read as superuser. */
    public static Object single(String sql, Object... params) throws Exception {
        try (Connection c = PostgresSupport.superuser(); PreparedStatement s = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                s.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = s.executeQuery()) {
                return rs.next() ? rs.getObject(1) : null;
            }
        }
    }

    public static long count(String sql, Object... params) throws Exception {
        try (Connection c = PostgresSupport.superuser(); PreparedStatement s = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                s.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    String verificationToken(UUID organizationId) throws Exception {
        try (Connection c = PostgresSupport.superuser();
             PreparedStatement s = c.prepareStatement("SELECT body FROM email_outbox WHERE organization_id = ?")) {
            s.setObject(1, organizationId);
            try (ResultSet rs = s.executeQuery()) {
                assertThat(rs.next()).as("an e-mail was recorded").isTrue();
                Matcher m = Pattern.compile("http://app\\.test/signup/verify\\?token=([A-Za-z0-9_-]+)").matcher(rs.getString(1));
                assertThat(m.find()).as("the e-mail holds the verification link").isTrue();
                return m.group(1);
            }
        }
    }

    @Test
    void signupCreatesAPendingOrganizationAndItsFirstAdmin() throws Exception {
        MvcResult result = signup("Admin.One@Example.com");
        UUID organizationId = UUID.fromString(json(result, "$.organizationId"));
        assertThat(json(result, "$.status")).isEqualTo("PENDING_PAYMENT");
        assertThat(json(result, "$.signupToken")).hasSizeGreaterThan(40);

        assertThat(count("SELECT count(*) FROM organization WHERE id = ? AND status = 'PENDING_PAYMENT' AND plan_code = 'PRO' AND type = 'clinic'", organizationId)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM membership WHERE organization_id = ? AND role = 'ORG_ADMIN' AND email = 'admin.one@example.com' AND NOT email_verified", organizationId)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM audit_log WHERE organization_id = ? AND code = 'ORG_CREATED'", organizationId)).isEqualTo(1);
        assertThat(identity.subjectsByEmail).containsKey("admin.one@example.com");
        // the password is handed to the identity provider only, never stored
        assertThat(count("""
                SELECT count(*) FROM (SELECT body AS t FROM email_outbox UNION ALL SELECT detail FROM audit_log
                UNION ALL SELECT display_name FROM membership UNION ALL SELECT name FROM organization) x WHERE t LIKE ?""", "%" + PASSWORD + "%")).isZero();
    }

    @Test
    void theVerificationLinkVerifiesOnceOnly() throws Exception {
        MvcResult result = signup("verify.me@example.com");
        UUID organizationId = UUID.fromString(json(result, "$.organizationId"));
        String token = verificationToken(organizationId);

        mvc.perform(post("/api/platform/signup/verify").contentType(MediaType.APPLICATION_JSON).content("{\"token\":\"" + token + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.verified").value(true));
        assertThat(count("SELECT count(*) FROM membership WHERE organization_id = ? AND email_verified", organizationId)).isEqualTo(1);
        assertThat(identity.verified).contains(identity.subjectsByEmail.get("verify.me@example.com"));

        mvc.perform(post("/api/platform/signup/verify").contentType(MediaType.APPLICATION_JSON).content("{\"token\":\"" + token + "\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
        mvc.perform(post("/api/platform/signup/verify").contentType(MediaType.APPLICATION_JSON).content("{\"token\":\"made-up\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
    }

    @Test
    void theSignupStatusNeedsItsTokenAndGivesTheFirstMonthProrata() throws Exception {
        MvcResult result = signup("status@example.com");
        String id = json(result, "$.signupId");

        mvc.perform(get("/api/platform/signup/" + id).header("X-Signup-Token", "wrong")).andExpect(status().isNotFound());
        mvc.perform(get("/api/platform/signup/" + UUID.randomUUID()).header("X-Signup-Token", json(result, "$.signupToken")))
                .andExpect(status().isNotFound());
        // frozen clock: 2026-11-21 in Casablanca -> 10 days out of 30, then a full month on Dec 1
        mvc.perform(get("/api/platform/signup/" + id).header("X-Signup-Token", json(result, "$.signupToken")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_PAYMENT"))
                .andExpect(jsonPath("$.emailVerified").value(false))
                .andExpect(jsonPath("$.checkout.periodStart").value("2026-11-21"))
                .andExpect(jsonPath("$.checkout.periodEnd").value("2026-11-30"))
                .andExpect(jsonPath("$.checkout.days").value(10))
                .andExpect(jsonPath("$.checkout.daysInMonth").value(30))
                .andExpect(jsonPath("$.checkout.nextFullPayment").value("2026-12-01"));
        mvc.perform(get("/api/platform/signup/" + id + "/emails").header("X-Signup-Token", json(result, "$.signupToken")))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].recipient").value("status@example.com"));
    }

    @Test
    void anEmailAlreadyUsedIsRefusedAndCreatesNothing() throws Exception {
        signup("taken@example.com");
        long organizations = count("SELECT count(*) FROM organization");
        mvc.perform(post("/api/platform/signup").contentType(MediaType.APPLICATION_JSON).content(body("taken@example.com")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EMAIL_TAKEN"));
        assertThat(count("SELECT count(*) FROM organization")).isEqualTo(organizations);
    }

    @Test
    void aFailureAfterTheAccountWasCreatedLeavesNothingBehind() throws Exception {
        long organizations = count("SELECT count(*) FROM organization");
        PlatformTestConfiguration.EMAIL_FAILS.set(true);
        try {
            mvc.perform(post("/api/platform/signup").contentType(MediaType.APPLICATION_JSON).content(body("rollback@example.com")));
        } catch (Exception expected) {
            // the failure surfaces as an error; what matters is what remains
        }
        assertThat(count("SELECT count(*) FROM organization")).isEqualTo(organizations);
        assertThat(identity.subjectsByEmail).doesNotContainKey("rollback@example.com");
        assertThat(identity.deleted).isNotEmpty();
    }

    @Test
    void invalidSignupsAreRefused() throws Exception {
        for (String bad : new String[]{
                body("not-an-email"),
                body("short@example.com").replace(PASSWORD, "short"),
                body("type@example.com").replace("\"clinic\"", "\"bank\""),
                body("plan@example.com").replace("\"PRO\"", "\"GOLD\"")}) {
            mvc.perform(post("/api/platform/signup").contentType(MediaType.APPLICATION_JSON).content(bad))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID"));
        }
    }

    @Test
    void plansAreReferenceData() throws Exception {
        mvc.perform(get("/api/platform/plans"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].code").value("ESSENTIEL"))
                .andExpect(jsonPath("$[0].maxSites").value(1))
                .andExpect(jsonPath("$[2].maxSites").doesNotExist())
                .andExpect(jsonPath("$[2].modules[5]").value("AUDIT"));
    }
}
