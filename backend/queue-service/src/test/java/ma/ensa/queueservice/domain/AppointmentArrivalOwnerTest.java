package ma.ensa.queueservice.domain;

import ma.ensa.queueservice.isolation.QueueTestDatabase;
import ma.ensa.queueservice.web.InternalBookingQueueController.Arrival;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Regression: the ticket created by a citizen's check-in belongs to that citizen (owner_subject),
 * so "Mon espace" lists it. It used to be created without an owner. The check-in stays idempotent:
 * a second arrival for the same appointment returns the same ticket.
 */
@SpringBootTest(properties = "tiko.queue.call-expiry-poll-ms=3600000")
class AppointmentArrivalOwnerTest {

    static final String URL = QueueTestDatabase.create("queue_arrival_owner");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> URL);
        registry.add("spring.datasource.username", () -> QueueTestDatabase.APP_USER);
        registry.add("spring.datasource.password", () -> QueueTestDatabase.APP_PASSWORD);
        registry.add("tiko.context.key", () -> QueueTestDatabase.KEY);
    }

    @Autowired
    PublicQueueService queues;

    @Test
    void theAppointmentTicketBelongsToTheCitizenAndIsCreatedOnce() throws Exception {
        try (Connection c = QueueTestDatabase.superuser(URL); Statement s = c.createStatement()) {
            s.execute("INSERT INTO establishment (id, organization_id, site_id) VALUES ('site-o', 'org-o', 'site-o')");
            s.execute("""
                    INSERT INTO service_queue (id, avg_service_minutes, last_number, establishment_id, is_open,
                                               organization_id, site_id, public_code, name, prefix)
                    VALUES (901, 15, 0, 'site-o', true, 'org-o', 'site-o', 'owner-test', 'Accueil', 'A')""");
        }
        UUID appointment = UUID.randomUUID();
        // an assisted arrival (operator set) needs no entrance proof, which keeps the test on ownership
        var arrival = new Arrival(appointment, 901L, "org-o", "site-o", "Citoyen", "c@example.test", null,
                "operator-subject", "citizen-subject");

        UUID first = queues.takeForAppointment(arrival);
        UUID second = queues.takeForAppointment(arrival);

        assertThat(second).isEqualTo(first);
        try (Connection c = QueueTestDatabase.superuser(URL); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT owner_subject, count(*) OVER () FROM ticket WHERE appointment_id = '" + appointment + "'")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString(1)).isEqualTo("citizen-subject");
            assertThat(rs.getLong(2)).isEqualTo(1);
        }
    }
}
