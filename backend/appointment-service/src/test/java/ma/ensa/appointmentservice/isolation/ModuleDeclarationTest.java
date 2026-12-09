package ma.ensa.appointmentservice.isolation;

import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.Module;
import ma.ensa.tiko.context.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * Step 2C.2: every endpoint of appointment-service declares its plan module, or NONE. An endpoint
 * that needs a module refuses a caller whose plan lacks it (403 MODULE_LOCKED) and lets a caller
 * whose plan has it through. A new endpoint without @Module fails the build.
 */
@org.springframework.boot.test.context.SpringBootTest
class ModuleDeclarationTest {

    static final String URL = AppointmentTestDatabase.create("appointment_modules");

    @org.springframework.test.context.DynamicPropertySource
    static void database(org.springframework.test.context.DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> URL);
        registry.add("spring.datasource.username", () -> AppointmentTestDatabase.APP_USER);
        registry.add("spring.datasource.password", () -> AppointmentTestDatabase.APP_PASSWORD);
        registry.add("tiko.context.key", () -> AppointmentTestDatabase.KEY);
    }

    @Autowired
    org.springframework.web.context.WebApplicationContext context;
    @Autowired
    org.springframework.boot.web.servlet.FilterRegistrationBean<ma.ensa.tiko.context.TenantContextFilter> tenantContextFilter;
    org.springframework.test.web.servlet.MockMvc mvc;

    @org.junit.jupiter.api.BeforeEach
    void mockMvc() {
        mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(context).addFilters(tenantContextFilter.getFilter()).build();
    }


    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping mappings;

    final ContextSigner signer = new ContextSigner(AppointmentTestDatabase.KEY, Clock.systemUTC(), Duration.ofSeconds(30));

    /** "METHOD /path" -> module, for every endpoint of the service. */
    Map<String, String> declared() {
        Map<String, String> all = new TreeMap<>();
        for (Map.Entry<RequestMappingInfo, HandlerMethod> e : mappings.getHandlerMethods().entrySet()) {
            Module module = e.getValue().getMethodAnnotation(Module.class);
            for (String pattern : e.getKey().getPathPatternsCondition().getPatternValues()) {
                if (pattern.startsWith("/error")) {
                    continue;
                }
                e.getKey().getMethodsCondition().getMethods()
                        .forEach(m -> all.put(m.name() + " " + pattern, module == null ? null : module.value()));
            }
        }
        return all;
    }

    @Test
    void everyEndpointDeclaresItsModuleOrNone() {
        List<String> undeclared = new ArrayList<>();
        declared().forEach((endpoint, module) -> {
            if (module == null) {
                undeclared.add(endpoint);
            }
        });
        assertThat(undeclared).as("endpoints without @Module").isEmpty();
        assertThat(declared()).isNotEmpty();
    }

    @Test
    void anEndpointWithAModuleRefusesAPlanWithoutIt() throws Exception {
        for (Map.Entry<String, String> e : declared().entrySet()) {
            if (Module.NONE.equals(e.getValue())) {
                continue;
            }
            String[] parts = e.getKey().split(" ", 2);
            String path = parts[1].replaceAll("\\{[^}]+}", UUID.randomUUID().toString());
            TenantContext without = new TenantContext("subject", "", UUID.randomUUID().toString(), "ACTIVE", "ORG_ADMIN", List.of(), false);
            MvcResult refused = mvc.perform(request(HttpMethod.valueOf(parts[0]), path).with(signed(without))
                    .contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn();
            assertThat(refused.getResponse().getStatus()).as(e.getKey() + " without " + e.getValue()).isEqualTo(403);
            assertThat(refused.getResponse().getContentAsString()).as(e.getKey()).contains("MODULE_LOCKED");
            MvcResult allowed = mvc.perform(request(HttpMethod.valueOf(parts[0]), path).with(signed(without.withModules(List.of(e.getValue()))))
                    .contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn();
            assertThat(allowed.getResponse().getContentAsString()).as(e.getKey() + " with " + e.getValue()).doesNotContain("MODULE_LOCKED");
        }
    }

    /** Paths served without a caller: their own rules apply (signature, token, public code). */
    static final List<String> NO_CALLER = List.of("/api/public/", "/api/platform/plans", "/api/platform/signup", "/api/platform/webhooks/", "/api/platform/payments/");

    /** Step 2C.3: SUPPORT reads, never writes: every write endpoint of the service answers 403. */
    @Test
    void supportCannotWriteAnywhere() throws Exception {
        TenantContext support = new TenantContext("support", "help@provider.test", UUID.randomUUID().toString(), "ACTIVE", "SUPPORT",
                List.of("site-1"), false, List.of("MANAGER_ROLE", "TICKET_TRANSFER", "BRANDING", "EXPORT", "REMINDERS", "FULL_STATS", "AUDIT"));
        List<String> writes = new ArrayList<>();
        for (String endpoint : declared().keySet()) {
            String[] parts = endpoint.split(" ", 2);
            if (parts[0].equals("GET") || NO_CALLER.stream().anyMatch(parts[1]::startsWith)) {
                continue;
            }
            writes.add(endpoint);
            String path = parts[1].replaceAll("\\{[^}]+}", UUID.randomUUID().toString());
            MvcResult result = mvc.perform(request(HttpMethod.valueOf(parts[0]), path).with(signed(support))
                    .contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn();
            assertThat(result.getResponse().getStatus()).as("SUPPORT " + endpoint).isEqualTo(403);
            assertThat(result.getResponse().getContentAsString()).as("SUPPORT " + endpoint).contains("FORBIDDEN");
        }
        assertThat(writes).as("write endpoints checked").isNotEmpty();
    }

    RequestPostProcessor signed(TenantContext caller) {
        return r -> {
            signer.sign(caller, r.getMethod(), r.getRequestURI()).forEach(r::addHeader);
            return r;
        };
    }
}
