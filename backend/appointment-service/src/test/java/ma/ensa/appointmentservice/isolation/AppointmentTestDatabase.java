package ma.ensa.appointmentservice.isolation;

import org.testcontainers.postgresql.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * One Postgres for the test JVM, set up like production: the service connects as an ordinary role
 * that owns its database. A superuser would bypass row-level security and prove nothing.
 * {@link #superuser(String)} is the test's own view of what is really stored.
 */
public final class AppointmentTestDatabase {

    public static final String APP_USER = "appointments";
    public static final String APP_PASSWORD = "appointments-test";
    public static final String KEY = "appointment-service-test-key-0123456789abcdef";

    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
        try (Connection c = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement s = c.createStatement()) {
            s.execute("CREATE ROLE " + APP_USER + " LOGIN PASSWORD '" + APP_PASSWORD + "' NOSUPERUSER NOBYPASSRLS");
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private AppointmentTestDatabase() {
    }

    /** A new empty database owned by the service role. */
    public static synchronized String create(String name) {
        try (Connection c = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement s = c.createStatement()) {
            s.execute("CREATE DATABASE " + name + " OWNER " + APP_USER);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        return "jdbc:postgresql://" + POSTGRES.getHost() + ":" + POSTGRES.getMappedPort(5432) + "/" + name;
    }

    public static Connection superuser(String url) throws SQLException {
        return DriverManager.getConnection(url, POSTGRES.getUsername(), POSTGRES.getPassword());
    }
}
