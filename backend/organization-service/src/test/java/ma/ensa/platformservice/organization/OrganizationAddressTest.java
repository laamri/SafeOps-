package ma.ensa.platformservice.organization;

import com.jayway.jsonpath.JsonPath;
import ma.ensa.platformservice.PlatformIntegrationTest;
import ma.ensa.platformservice.PostgresSupport;
import ma.ensa.platformservice.SignupTest;
import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * API: each organization has its own readable address, {@code <handle>.<tenant domain>}. The
 * gateway resolves the address to the organization; there is no public list of organizations.
 */
@TestPropertySource(properties = {"tiko.tenant.domain=tiko.test", "tiko.tenant.scheme=https"})
class OrganizationAddressTest extends PlatformIntegrationTest {

    final ContextSigner signer = new ContextSigner(KEY, Clock.systemUTC(), Duration.ofSeconds(30));

    RequestPostProcessor as(TenantContext caller) {
        return r -> {
            signer.sign(caller, r.getMethod(), r.getRequestURI()).forEach(r::addHeader);
            return r;
        };
    }

    record Org(UUID id, TenantContext admin) {}

    Org signup(String organizationName) throws Exception {
        String email = UUID.randomUUID() + "@address.test";
        String json = mvc.perform(post("/api/platform/signup").contentType(MediaType.APPLICATION_JSON)
                        .content(SignupTest.body(email).replace("Clinique Test", organizationName)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(JsonPath.read(json, "$.organizationId"));
        String subject = identity.subjectsByEmail.get(email);
        return new Org(id, new TenantContext(subject, email, id.toString(), "ACTIVE", "ORG_ADMIN", List.of(), false));
    }

    static String handle(UUID organization) throws Exception {
        try (Connection c = PostgresSupport.superuser(); PreparedStatement s = c.prepareStatement("SELECT handle FROM organization WHERE id = ?")) {
            s.setObject(1, organization);
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                return rs.getString(1);
            }
        }
    }

    static void setStatus(UUID organization, String value) throws Exception {
        try (Connection c = PostgresSupport.superuser(); Statement s = c.createStatement()) {
            s.execute("UPDATE organization SET status = '" + value + "', suspension_reason = "
                    + ("SUSPENDED".equals(value) ? "'MANUAL'" : "NULL") + " WHERE id = '" + organization + "'");
        }
    }

    @Test
    void twoOrganizationsWithTheSameNameGetTwoAddresses() throws Exception {
        String name = "Centre " + UUID.randomUUID().toString().substring(0, 8);
        Org first = signup(name);
        Org second = signup(name);
        String expected = Handles.suggest(name);
        assertThat(handle(first.id())).isEqualTo(expected);
        assertThat(handle(second.id())).startsWith(expected + "-").isNotEqualTo(handle(first.id()));
    }

    @Test
    void theAdminReadsAndChangesTheAddressOfTheirOwnOrganizationOnly() throws Exception {
        Org a = signup("Adresse A " + UUID.randomUUID().toString().substring(0, 6));
        Org b = signup("Adresse B " + UUID.randomUUID().toString().substring(0, 6));
        String wanted = "addr-" + UUID.randomUUID().toString().substring(0, 8);

        mvc.perform(put("/api/platform/workspace/address").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"handle\":\"" + wanted + "\"}").with(as(a.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.handle").value(wanted))
                .andExpect(jsonPath("$.url").value("https://" + wanted + ".tiko.test"));
        assertThat(handle(a.id())).isEqualTo(wanted);
        mvc.perform(get("/api/platform/workspace/address").with(as(a.admin()))).andExpect(jsonPath("$.handle").value(wanted));

        // taken, reserved or malformed: refused, nothing changes
        String before = handle(b.id());
        mvc.perform(put("/api/platform/workspace/address").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"handle\":\"" + wanted + "\"}").with(as(b.admin())))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("HANDLE_TAKEN"));
        for (String bad : List.of("www", "ab", "fit_x", "a.b", "-x-", "a--b")) {
            mvc.perform(put("/api/platform/workspace/address").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"handle\":\"" + bad + "\"}").with(as(b.admin()))).andExpect(status().isBadRequest());
        }
        assertThat(handle(b.id())).isEqualTo(before);

        // a manager is not an admin
        TenantContext manager = new TenantContext("manager-" + a.id(), "m@address.test", a.id().toString(), "ACTIVE", "MANAGER", List.of(), false);
        mvc.perform(put("/api/platform/workspace/address").contentType(MediaType.APPLICATION_JSON)
                .content("{\"handle\":\"other-" + wanted + "\"}").with(as(manager))).andExpect(status().isForbidden());
    }

    @Test
    void theGatewayResolvesALiveAddressOnly() throws Exception {
        Org a = signup("Resolution " + UUID.randomUUID().toString().substring(0, 6));
        String handle = handle(a.id());
        TenantContext gateway = TenantContext.service("api-gateway");

        // not paid yet: no address
        mvc.perform(get("/internal/tenant/resolve").param("host", handle + ".tiko.test").with(as(gateway))).andExpect(status().isNotFound());
        setStatus(a.id(), "ACTIVE");
        mvc.perform(get("/internal/tenant/resolve").param("host", handle + ".tiko.test").with(as(gateway)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.tenantId").value(a.id().toString()))
                .andExpect(jsonPath("$.slug").value("org-" + a.id()));
        // the technical address keeps working
        mvc.perform(get("/internal/tenant/resolve").param("host", "org-" + a.id() + ".tiko.test").with(as(gateway)))
                .andExpect(jsonPath("$.tenantId").value(a.id().toString()));
        mvc.perform(get("/internal/tenant/resolve").param("host", "nobody-" + handle + ".tiko.test").with(as(gateway))).andExpect(status().isNotFound());
        // only the gateway asks
        mvc.perform(get("/internal/tenant/resolve").param("host", handle + ".tiko.test").with(as(TenantContext.service("queue-service"))))
                .andExpect(status().isForbidden());
        setStatus(a.id(), "SUSPENDED");
        mvc.perform(get("/internal/tenant/resolve").param("host", handle + ".tiko.test").with(as(gateway))).andExpect(status().isNotFound());
    }

    @Test
    void theEntranceQrCodeOpensTheOrganizationsOwnAddress() throws Exception {
        Org a = signup("Entree " + UUID.randomUUID().toString().substring(0, 6));
        setStatus(a.id(), "ACTIVE");
        mvc.perform(get("/api/platform/workspace/arrival-code").with(as(a.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.address").value("https://" + handle(a.id()) + ".tiko.test"))
                .andExpect(jsonPath("$.proof").isNotEmpty());
    }

    @Test
    void thereIsNoPublicListOfOrganizations() throws Exception {
        int code = mvc.perform(get("/api/public/organizations")).andReturn().getResponse().getStatus();
        assertThat(code).isIn(401, 404, 405);
    }
}
