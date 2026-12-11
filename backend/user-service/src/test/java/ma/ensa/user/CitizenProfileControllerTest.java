package ma.ensa.user;

import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextFilter;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Clock;
import java.time.Duration;
import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CitizenProfileControllerTest {
    @Test
    void profileRequiresASignedCitizenContext() throws Exception {
        String path = "/api/citizen/me";
        var signer = new ContextSigner("local-test-signing-key-for-citizen-profiles", Clock.systemUTC(), Duration.ofSeconds(30));
        var mvc = MockMvcBuilders.standaloneSetup(new CitizenProfileController())
                .addFilters(new TenantContextFilter(signer, List.of(), List.of(), List.of("/internal/**"))).build();
        mvc.perform(get(path)).andExpect(status().isUnauthorized());

        var citizen = new TenantContext("citizen", "citizen@example.test", "", "", TenantContext.CITIZEN, List.of(), false);
        var request = get(path);
        signer.sign(citizen, "GET", path).forEach(request::header);
        mvc.perform(request).andExpect(status().isOk()).andExpect(content().json("""
                {"email":"citizen@example.test"}
                """));
    }
}
