package ma.ensa.platformservice;

import ma.ensa.tiko.context.TenantContextFilter;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/** Base for tests that drive the whole service (MockMvc) on the shared test Postgres. */
@SpringBootTest
@Import(PlatformTestConfiguration.class)
public abstract class PlatformIntegrationTest {

    public static final String KEY = "platform-service-test-key-0123456789abcdef";
    public static final String FAKE_SECRET = "fake-webhook-secret-for-tests-0123456789abcdef";

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", PostgresSupport::jdbcUrl);
        registry.add("spring.datasource.username", () -> PostgresSupport.APP_USER);
        registry.add("spring.datasource.password", () -> PostgresSupport.APP_PASSWORD);
        registry.add("platform.public-url", () -> "http://app.test");
        registry.add("tiko.context.key", () -> KEY);
        registry.add("platform.payments.provider", () -> "fake");
        registry.add("platform.billing.scheduler-enabled", () -> "false");
        registry.add("platform.payments.fake-webhook-secret", () -> FAKE_SECRET);
    }

    @Autowired
    protected WebApplicationContext context;

    @Autowired
    protected TestIdentityProvider identity;

    /** The real filter, as the service registers it (plain MockMvc would skip servlet filters). */
    @Autowired
    protected FilterRegistrationBean<TenantContextFilter> tenantContextFilter;

    protected MockMvc mvc;

    @BeforeEach
    void mockMvc() {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(tenantContextFilter.getFilter()).build();
        PlatformTestConfiguration.EMAIL_FAILS.set(false);
        PlatformTestConfiguration.TRANSPORT_FAILS.set(false);
        PlatformTestConfiguration.CLOCK.set(PlatformTestConfiguration.NOW);
    }
}
