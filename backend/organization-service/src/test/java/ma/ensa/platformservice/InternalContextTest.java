package ma.ensa.platformservice;

import com.jayway.jsonpath.JsonPath;
import ma.ensa.tiko.context.ContextHeaders;
import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.sql.Connection;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The gateway's question "which organization, role and sites for this user?", answered from the database. */
class InternalContextTest extends PlatformIntegrationTest {

    final ContextSigner signer = new ContextSigner(KEY, Clock.systemUTC(), Duration.ofSeconds(30));

    RequestPostProcessor signedAs(TenantContext caller) {
        return r -> {
            signer.sign(caller, r.getMethod(), r.getRequestURI()).forEach(r::addHeader);
            return r;
        };
    }

    MockHttpServletRequestBuilder ask(String subject) {
        return get("/internal/context").param("subject", subject).with(signedAs(TenantContext.service("api-gateway")));
    }

    /** A signup, plus two sites with the admin explicitly assigned to both. */
    record Org(UUID id, String adminSubject, UUID site1, UUID site2) {
    }

    Org organization(String email, String plan) throws Exception {
        String created = mvc.perform(post("/api/platform/signup").contentType(MediaType.APPLICATION_JSON)
                        .content(SignupTest.body(email).replace("\"PRO\"", "\"" + plan + "\"")))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(JsonPath.read(created, "$.organizationId"));
        UUID site1 = UUID.randomUUID();
        UUID site2 = UUID.randomUUID();
        try (Connection c = PostgresSupport.superuser(); Statement s = c.createStatement()) {
            for (UUID site : List.of(site1, site2)) {
                s.execute(("INSERT INTO site (id, organization_id, name, city, address, short_name, color, tint, opens_at, closes_at, created_at)"
                        + " VALUES ('%s', '%s', 'S', 'C', 'A', 'S', '#1fa38a', '#e0f4ec', '09:00', '17:00', now())").formatted(site, id));
                s.execute(("INSERT INTO membership_site (membership_id, site_id, organization_id)"
                        + " SELECT id, '%s', organization_id FROM membership WHERE organization_id = '%s'").formatted(site, id));
            }
        }
        return new Org(id, identity.subjectsByEmail.get(email), site1, site2);
    }

    @Test
    void theAdminGetsTheirOrganizationStatusRoleAndSites() throws Exception {
        Org org = organization("ctx.admin@example.com", "PRO");
        mvc.perform(ask(org.adminSubject()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.organizationId").value(org.id().toString()))
                .andExpect(jsonPath("$.organizationStatus").value("PENDING_PAYMENT"))
                .andExpect(jsonPath("$.role").value("ORG_ADMIN"))
                .andExpect(jsonPath("$.siteIds.length()").value(2))
                .andExpect(jsonPath("$.readOnly").value(false))
                // the plan's modules travel with the context: the services check them
                .andExpect(jsonPath("$.modules[?(@ == 'TICKET_TRANSFER')]").exists())
                .andExpect(jsonPath("$.modules[?(@ == 'AUDIT')]").doesNotExist());
    }

    @Test
    void aStrangerOrAnOrganizationTheUserIsNotInGivesNothing() throws Exception {
        Org org = organization("ctx.other@example.com", "PRO");
        mvc.perform(ask(UUID.randomUUID().toString())).andExpect(status().isOk()).andExpect(jsonPath("$.organizationId").value(""));
        mvc.perform(get("/internal/context").param("subject", org.adminSubject()).param("organization", UUID.randomUUID().toString())
                        .with(signedAs(TenantContext.service("api-gateway"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.organizationId").value(""));
    }

    @Test
    void aManagerWithoutTheManagerModuleActsAsAnAgent() throws Exception {
        Org org = organization("ctx.essentiel@example.com", "ESSENTIEL");
        try (Connection c = PostgresSupport.superuser(); Statement s = c.createStatement()) {
            s.execute("UPDATE membership SET role = 'MANAGER' WHERE organization_id = '" + org.id() + "'");
        }
        mvc.perform(ask(org.adminSubject())).andExpect(jsonPath("$.role").value("AGENT"));
        mvc.perform(ask(org.adminSubject())).andExpect(jsonPath("$.modules.length()").value(0));
    }

    @Test
    void anInactiveMembershipGivesNothing() throws Exception {
        Org org = organization("ctx.inactive@example.com", "PRO");
        try (Connection c = PostgresSupport.superuser(); Statement s = c.createStatement()) {
            s.execute("UPDATE membership SET active = false WHERE organization_id = '" + org.id() + "'");
        }
        mvc.perform(ask(org.adminSubject())).andExpect(jsonPath("$.organizationId").value(""));
    }

    @Test
    void onlyASignedServiceMayAsk() throws Exception {
        Org org = organization("ctx.guard@example.com", "PRO");
        // a member of the organization, correctly signed, is still not a service
        TenantContext member = new TenantContext(org.adminSubject(), "", org.id().toString(), "ACTIVE", "ORG_ADMIN", List.of(), false);
        mvc.perform(get("/internal/context").param("subject", org.adminSubject()).with(signedAs(member))).andExpect(status().isForbidden());
        // forged headers, no signature
        mvc.perform(get("/internal/context").param("subject", org.adminSubject())
                        .header(ContextHeaders.SUBJECT, "api-gateway").header(ContextHeaders.ROLE, "SERVICE"))
                .andExpect(status().isUnauthorized());
        // and a service context is useless anywhere else
        mvc.perform(get("/api/platform/signup/" + UUID.randomUUID()).header("X-Signup-Token", "x")
                .with(signedAs(TenantContext.service("api-gateway")))).andExpect(status().isNotFound());
    }
}
