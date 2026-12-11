package ma.ensa.platformservice;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A fresh start: the service boots on an empty database, migrates it, reports healthy, and holds
 * reference data only. No organization, site, membership or audit line exists until a real flow
 * creates one.
 */
@SpringBootTest
class FreshStartTest {

    static final String URL = PostgresSupport.freshDatabase("platform_fresh_start");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> URL);
        registry.add("spring.datasource.username", () -> PostgresSupport.APP_USER);
        registry.add("spring.datasource.password", () -> PostgresSupport.APP_PASSWORD);
        registry.add("tiko.context.key", () -> PlatformIntegrationTest.KEY);
    }

    @Autowired
    WebApplicationContext context;


    @Test
    void healthIsUp() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).build();
        String body = mvc.perform(get("/actuator/health")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(body).contains("\"UP\"");
    }

    @Test
    void freshDatabaseHasNoBusinessData() throws Exception {
        try (Connection connection = PostgresSupport.superuser(URL); Statement statement = connection.createStatement()) {
            for (String table : List.of("organization", "site", "membership", "membership_site",
                    "email_verification", "signup_session", "email_outbox", "audit_log")) {
                try (ResultSet rows = statement.executeQuery("SELECT count(*) FROM " + table)) {
                    rows.next();
                    assertThat(rows.getLong(1)).as(table).isZero();
                }
            }
        }
    }

    @Test
    void referencePlansAreThere() throws Exception {
        try (Connection connection = PostgresSupport.superuser(URL); Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT code, max_sites, max_staff FROM plan ORDER BY rank")) {
            StringBuilder plans = new StringBuilder();
            while (rows.next()) {
                plans.append(rows.getString(1)).append(':').append(rows.getObject(2)).append('/').append(rows.getObject(3)).append(' ');
            }
            assertThat(plans.toString().trim()).isEqualTo("ESSENTIEL:1/3 PRO:3/10 MULTI_SITES:null/null");
        }
    }
}
