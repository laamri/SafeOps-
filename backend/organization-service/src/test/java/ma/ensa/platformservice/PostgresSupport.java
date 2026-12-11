package ma.ensa.platformservice;

import org.testcontainers.postgresql.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * One Postgres for the test JVM, set up like production: the service connects as an ordinary
 * role that owns its database (never a superuser, which would bypass row-level security).
 * {@link #superuser()} is the test's own back door to check what is really in the tables.
 */
public final class PostgresSupport {

    public static final String APP_USER = "platform";
    public static final String APP_PASSWORD = "platform-test";
    public static final String DATABASE = "platform";

    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
        try (Connection connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE ROLE " + APP_USER + " LOGIN PASSWORD '" + APP_PASSWORD + "' NOSUPERUSER NOBYPASSRLS");
            statement.execute("CREATE DATABASE " + DATABASE + " OWNER " + APP_USER);
        } catch (SQLException e) {
            throw new IllegalStateException("could not prepare the test database", e);
        }
    }

    private PostgresSupport() {
    }

    public static String jdbcUrl() {
        return "jdbc:postgresql://" + POSTGRES.getHost() + ":" + POSTGRES.getMappedPort(5432) + "/" + DATABASE;
    }

    /** A second, empty database owned by the service role (for tests that need a truly fresh start). */
    public static synchronized String freshDatabase(String name) {
        try (Connection connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + name + " OWNER " + APP_USER);
        } catch (SQLException e) {
            throw new IllegalStateException("could not create database " + name, e);
        }
        return "jdbc:postgresql://" + POSTGRES.getHost() + ":" + POSTGRES.getMappedPort(5432) + "/" + name;
    }

    /** Superuser connection to any database of the test server. */
    public static Connection superuser(String jdbcUrl) throws SQLException {
        return DriverManager.getConnection(jdbcUrl, POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    /** A superuser connection to the service database: sees every row, whatever the policies. */
    public static Connection superuser() throws SQLException {
        return DriverManager.getConnection(jdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    /** A connection as the service's own role. */
    public static Connection appUser() throws SQLException {
        return DriverManager.getConnection(jdbcUrl(), APP_USER, APP_PASSWORD);
    }
}
