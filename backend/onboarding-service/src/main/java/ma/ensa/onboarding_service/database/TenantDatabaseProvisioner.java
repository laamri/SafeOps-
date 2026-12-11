package ma.ensa.onboarding_service.database;

import org.flywaydb.core.Flyway;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Properties;
import java.util.UUID;

/** A one-shot operational command. The web service never receives any of these credentials. */
public final class TenantDatabaseProvisioner {
    private static final String[] SCHEMAS = {"queue", "appointment"};

    private TenantDatabaseProvisioner() {}

    public static void run(UUID tenant) {
        var database = databaseName(tenant);
        var url = required("TIKO_TENANT_JDBC_BASE");
        if (!url.startsWith("jdbc:postgresql://") || !url.endsWith("/") || url.contains("?")) {
            throw new IllegalArgumentException("Use a PostgreSQL JDBC server URL ending in /");
        }
        var admin = credentials("TIKO_TENANT_PROVISIONER");
        try (var registry = DriverManager.getConnection(url + "postgres", admin)) {
            execute(registry, "SELECT pg_advisory_lock(hashtext('" + database + "'))");
            if (!exists(registry, "SELECT 1 FROM pg_database WHERE datname=?", database)) {
                execute(registry, "CREATE DATABASE " + database);
            }
            try (var target = DriverManager.getConnection(url + database, admin)) {
                execute(target, "REVOKE ALL ON DATABASE " + database + " FROM PUBLIC");
                execute(target, "REVOKE CREATE ON SCHEMA public FROM PUBLIC");
                for (String schema : SCHEMAS) prepare(target, url + database, database, schema);
                for (String schema : SCHEMAS) verifyRuntime(url + database, schema);
            }
            System.out.println("Tenant database validated: " + database);
        } catch (SQLException failure) {
            throw new IllegalStateException("Tenant database provisioning failed (SQLSTATE " + failure.getSQLState() + ")");
        }
    }

    static String databaseName(UUID tenant) {
        return "tiko_" + tenant.toString().replace("-", "");
    }

    private static void prepare(Connection admin, String url, String database, String schema) throws SQLException {
        String prefix = "TIKO_TENANT_" + schema.toUpperCase(Locale.ROOT);
        var owner = credentials(prefix + "_MIGRATOR");
        var app = credentials(prefix + "_APP");
        String ownerRole = identifier(owner.getProperty("user"));
        String appRole = identifier(app.getProperty("user"));
        if (ownerRole.equals(appRole) || !restrictedLogin(admin, ownerRole) || !restrictedLogin(admin, appRole)) {
            throw new IllegalArgumentException("Schema migration and runtime roles must be distinct non-privileged logins");
        }
        execute(admin, "CREATE SCHEMA IF NOT EXISTS " + schema + " AUTHORIZATION " + ownerRole);
        if (!exists(admin, "SELECT 1 FROM pg_namespace WHERE nspname=? AND nspowner=(SELECT oid FROM pg_roles WHERE rolname='" + ownerRole + "')", schema)) {
            throw new IllegalStateException("Unexpected schema owner for " + schema);
        }
        execute(admin, "GRANT CONNECT ON DATABASE " + database + " TO " + ownerRole + ", " + appRole);
        execute(admin, "REVOKE ALL ON SCHEMA " + schema + " FROM PUBLIC");
        execute(admin, "GRANT USAGE ON SCHEMA " + schema + " TO " + appRole);
        var flyway = Flyway.configure().dataSource(url, ownerRole, owner.getProperty("password"))
                .schemas(schema).defaultSchema(schema).locations("classpath:tenant-migrations/" + schema)
                .createSchemas(false).baselineOnMigrate(false).cleanDisabled(true).load();
        flyway.migrate();
        flyway.validate();
        execute(admin, "GRANT SELECT,INSERT,UPDATE,DELETE ON ALL TABLES IN SCHEMA " + schema + " TO " + appRole);
        execute(admin, "REVOKE ALL ON " + schema + ".flyway_schema_history FROM " + appRole);
        execute(admin, "GRANT USAGE,SELECT ON ALL SEQUENCES IN SCHEMA " + schema + " TO " + appRole);
    }

    private static void verifyRuntime(String url, String schema) throws SQLException {
        var credentials = credentials("TIKO_TENANT_" + schema.toUpperCase(Locale.ROOT) + "_APP");
        try (var check = DriverManager.getConnection(url, credentials)) {
            if (!exists(check, "SELECT 1 FROM pg_namespace WHERE nspname=? AND has_schema_privilege(oid,'USAGE') AND NOT has_schema_privilege(oid,'CREATE')", schema)) {
                throw new IllegalStateException("Runtime role does not have the expected schema permissions");
            }
            for (String other : SCHEMAS) {
                if (!other.equals(schema) && exists(check,
                        "SELECT 1 FROM pg_namespace WHERE nspname=? AND has_schema_privilege(oid,'USAGE')", other)) {
                    throw new IllegalStateException("Runtime role can access another service schema");
                }
            }
        }
    }

    private static boolean restrictedLogin(Connection connection, String role) throws SQLException {
        return exists(connection, """
                SELECT 1 FROM pg_roles WHERE rolname=? AND rolcanlogin
                AND NOT (rolsuper OR rolcreaterole OR rolcreatedb OR rolreplication OR rolbypassrls)
                """, role);
    }

    private static Properties credentials(String prefix) {
        var properties = new Properties();
        properties.setProperty("user", required(prefix + "_USER"));
        properties.setProperty("password", required(prefix + "_PASSWORD"));
        return properties;
    }

    private static String identifier(String value) {
        if (!value.matches("[a-z][a-z0-9_]{0,62}")) throw new IllegalArgumentException("Invalid PostgreSQL role name");
        return value;
    }

    private static String required(String name) {
        var value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing configuration: " + name);
        return value;
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement()) { statement.execute(sql); }
    }

    private static boolean exists(Connection connection, String sql, String value) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, value);
            try (var rows = statement.executeQuery()) { return rows.next(); }
        }
    }
}
