package ma.ensa.platformservice.organization;

import com.jayway.jsonpath.JsonPath;
import ma.ensa.platformservice.PlatformIntegrationTest;
import ma.ensa.platformservice.PostgresSupport;
import ma.ensa.platformservice.SignupTest;
import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * API, regression: an organization whose setup wizard was skipped has no site. A service it adds
 * must still get its queue (open, visible to citizens): the organization's first site is created
 * then, instead of the service staying closed without a word.
 */
class ServiceWithoutSiteTest extends PlatformIntegrationTest {

    @MockitoBean
    OrganizationQueueDirectory queues;

    final ContextSigner signer = new ContextSigner(KEY, Clock.systemUTC(), Duration.ofSeconds(30));

    RequestPostProcessor as(TenantContext caller) {
        return r -> {
            signer.sign(caller, r.getMethod(), r.getRequestURI()).forEach(r::addHeader);
            return r;
        };
    }

    static long count(String sql, UUID organization) throws Exception {
        try (Connection c = PostgresSupport.superuser(); PreparedStatement s = c.prepareStatement(sql)) {
            s.setObject(1, organization);
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    @Test
    void aServiceOfAnOrganizationWithoutSiteGetsItsQueueAndTheFirstSite() throws Exception {
        String email = UUID.randomUUID() + "@nosite.test";
        String signup = mvc.perform(post("/api/platform/signup").contentType(MediaType.APPLICATION_JSON)
                        .content(SignupTest.body(email).replace("Clinique Test", "Sans site " + UUID.randomUUID().toString().substring(0, 6))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID org = UUID.fromString(JsonPath.read(signup, "$.organizationId"));
        try (Connection c = PostgresSupport.superuser(); Statement s = c.createStatement()) {
            s.execute("UPDATE organization SET status = 'ACTIVE' WHERE id = '" + org + "'");
        }
        TenantContext admin = new TenantContext(identity.subjectsByEmail.get(email), email, org.toString(), "ACTIVE", "ORG_ADMIN", List.of(), false);
        assertThat(count("SELECT count(*) FROM site WHERE organization_id = ?", org)).isZero();

        String created = mvc.perform(post("/api/platform/workspace/services").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code":"DEPOT","name":"Dépôt","description":"","prefix":"D","durationMinutes":15,
                                 "appointmentEnabled":true,"walkInEnabled":true,"active":true,"queueCode":null}"""))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID service = UUID.fromString(JsonPath.read(created, "$.id"));
        when(queues.provision(eq(org), any(), any())).thenReturn(new OrganizationQueueDirectory.ProvisionedQueue(77L, "nosite-depot"));

        mvc.perform(post("/api/platform/workspace/services/" + service + "/queue").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.queueCode").value("nosite-depot"));

        assertThat(count("SELECT count(*) FROM site WHERE organization_id = ? AND NOT read_only", org)).isEqualTo(1);
        UUID site;
        try (Connection c = PostgresSupport.superuser(); PreparedStatement s = c.prepareStatement("SELECT id FROM site WHERE organization_id = ?")) {
            s.setObject(1, org);
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                site = rs.getObject(1, UUID.class);
            }
        }
        verify(queues).provision(eq(org), eq(site), any());
        assertThat(count("SELECT count(*) FROM organization_service_definition WHERE organization_id = ? AND queue_id = 77", org)).isEqualTo(1);
        // the administrator works on that site, as after the wizard
        assertThat(count("""
                SELECT count(*) FROM membership_site ms JOIN membership m ON m.id = ms.membership_id
                WHERE ms.organization_id = ? AND m.role = 'ORG_ADMIN'""", org)).isEqualTo(1);
    }
}
