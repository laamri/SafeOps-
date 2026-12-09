package ma.ensa.queueservice.isolation;

import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextHolder;
import ma.ensa.queueservice.domain.ServiceQueue;
import ma.ensa.queueservice.domain.ServiceQueueRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The guard cannot be forgotten: every table that holds organization_id must have row-level
 * security enabled AND forced, with a policy. A new table without it fails here.
 * And a fresh start holds no data at all.
 */
@SpringBootTest
class RowSecurityAndFreshStartTest {

    static final String URL = QueueTestDatabase.create("queue_fresh");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> URL);
        registry.add("spring.datasource.username", () -> QueueTestDatabase.APP_USER);
        registry.add("spring.datasource.password", () -> QueueTestDatabase.APP_PASSWORD);
        registry.add("tiko.context.key", () -> QueueTestDatabase.KEY);
        // no broker in this test: "healthy" here is about the database and the fresh data
        registry.add("management.health.rabbit.enabled", () -> "false");
    }

    @Autowired
    WebApplicationContext context;

    @Autowired
    ServiceQueueRepository queues;

    @Test
    void everyTenantTableIsGuardedByForcedRowLevelSecurity() throws Exception {
        List<String> unguarded = new ArrayList<>();
        List<String> guarded = new ArrayList<>();
        try (Connection c = QueueTestDatabase.superuser(URL); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("""
                     SELECT c.relname, c.relrowsecurity, c.relforcerowsecurity,
                            (SELECT count(*) FROM pg_policy p WHERE p.polrelid = c.oid) AS policies
                     FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                     WHERE n.nspname = 'public' AND c.relkind = 'r'
                       AND EXISTS (SELECT 1 FROM information_schema.columns col
                                   WHERE col.table_schema = 'public' AND col.table_name = c.relname AND col.column_name = 'organization_id')""")) {
            while (rs.next()) {
                (rs.getBoolean(2) && rs.getBoolean(3) && rs.getLong(4) > 0 ? guarded : unguarded).add(rs.getString(1));
            }
        }
        assertThat(unguarded).as("tables with organization_id but no forced row-level security").isEmpty();
        assertThat(guarded).contains("establishment", "service_queue", "ticket", "weekly_hours", "email_notice_outbox", "queue_change_outbox");
    }

    @Test
    void withoutACallerTheServiceSeesNothingEvenIfRowsExist() throws Exception {
        try (Connection c = QueueTestDatabase.superuser(URL); Statement s = c.createStatement()) {
            s.execute("INSERT INTO establishment (id, organization_id, site_id, active) VALUES ('s-x', 'org-x', 's-x', true)");
            s.execute("INSERT INTO service_queue (establishment_id, organization_id, site_id, name, prefix, avg_service_minutes, counter, last_number, is_open, public_code) VALUES ('s-x', 'org-x', 's-x', 'q', 'A', 5, 'P', 0, true, 'pc-x')");
        }
        try {
            assertThat(queues.findAll()).as("no caller: no row").isEmpty();
            TenantContext other = new TenantContext("u", "", "org-y", "ACTIVE", "ORG_ADMIN", List.of("s-x"), false);
            List<ServiceQueue> seenByOther = TenantContextHolder.runAs(other, "", queues::findAll);
            assertThat(seenByOther).as("right site id, wrong organization").isEmpty();
            TenantContext owner = new TenantContext("u", "", "org-x", "ACTIVE", "ORG_ADMIN", List.of("s-x"), false);
            List<ServiceQueue> seenByOwner = TenantContextHolder.runAs(owner, "", queues::findAll);
            assertThat(seenByOwner).as("the owner sees it").hasSize(1);
        } finally {
            try (Connection c = QueueTestDatabase.superuser(URL); Statement s = c.createStatement()) {
                s.execute("TRUNCATE ticket, weekly_hours, service_queue, establishment CASCADE");
            }
        }
    }

    @Test
    void aFreshStartHoldsNoDataAndIsHealthy() throws Exception {
        try (Connection c = QueueTestDatabase.superuser(URL); Statement s = c.createStatement()) {
            for (String table : List.of("establishment", "service_queue", "ticket", "weekly_hours")) {
                try (ResultSet rs = s.executeQuery("SELECT count(*) FROM " + table)) {
                    rs.next();
                    assertThat(rs.getLong(1)).as(table).isZero();
                }
            }
        }
        MockMvcBuilders.webAppContextSetup(context).build().perform(get("/actuator/health")).andExpect(status().isOk());
    }
}
