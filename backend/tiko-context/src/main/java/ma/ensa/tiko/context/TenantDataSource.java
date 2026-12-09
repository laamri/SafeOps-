package ma.ensa.tiko.context;

import org.springframework.jdbc.datasource.DelegatingDataSource;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/**
 * The single point every query goes through. Whenever a connection is taken from the pool, the
 * caller context of the current thread is written into the PostgreSQL session:
 * <pre>
 *   tiko.org_id    organization of the caller        tiko.site_ids  their sites, comma separated
 *   tiko.role      their role                        tiko.subject   their user id
 *   tiko.lookup    one narrow extra key (see TenantContextHolder), usually empty
 * </pre>
 * The row-level security policies of each table compare their organization_id / site_id with
 * these values, so every SELECT, UPDATE and DELETE only sees the caller's rows and every INSERT
 * must belong to the caller. When the connection goes back to the pool the values are cleared,
 * and a thread without context gets empty values: policies then match no row (fail closed).
 */
public class TenantDataSource extends DelegatingDataSource {

    static final String APPLY = "SELECT set_config('tiko.org_id', ?, false), set_config('tiko.site_ids', ?, false),"
            + " set_config('tiko.role', ?, false), set_config('tiko.subject', ?, false), set_config('tiko.lookup', ?, false)";

    public TenantDataSource(DataSource target) {
        super(target);
    }

    @Override
    public Connection getConnection() throws SQLException {
        return guard(super.getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return guard(super.getConnection(username, password));
    }

    /** Writes the current thread's context into the session of {@code connection}. */
    public static void apply(Connection connection) throws SQLException {
        TenantContext context = TenantContextHolder.current().orElse(null);
        write(connection,
                context == null ? "" : context.organizationId(),
                context == null ? "" : String.join(",", context.siteIds()),
                context == null ? "" : context.role(),
                context == null ? "" : context.subject(),
                TenantContextHolder.lookup());
    }

    private static void write(Connection connection, String org, String sites, String role, String subject, String lookup) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(APPLY)) {
            statement.setString(1, org);
            statement.setString(2, sites);
            statement.setString(3, role);
            statement.setString(4, subject);
            statement.setString(5, lookup);
            statement.execute();
        }
    }

    private static Connection guard(Connection connection) throws SQLException {
        apply(connection);
        return (Connection) Proxy.newProxyInstance(TenantDataSource.class.getClassLoader(), new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    if ("close".equals(method.getName()) && (args == null || args.length == 0)) {
                        // never hand a pooled connection back with a caller still attached
                        if (!connection.isClosed()) {
                            try {
                                write(connection, "", "", "", "", "");
                            } catch (SQLException ignored) {
                                // a broken connection is discarded by the pool anyway
                            }
                        }
                    }
                    if ("unwrap".equals(method.getName()) && args != null && args[0] == Connection.class) {
                        return proxy;
                    }
                    try {
                        return method.invoke(connection, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }
}
