package ma.ensa.tiko.context;

import org.springframework.jdbc.datasource.DataSourceUtils;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.function.Supplier;

/**
 * For the few flows that must change the caller context in the middle of a transaction (a signup
 * creates an organization and then writes as that organization): changes the thread's context
 * AND re-applies it to the connection the current transaction already holds.
 */
public class TenantDatabase {

    private final DataSource dataSource;

    public TenantDatabase(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /** From now on in this thread and transaction, act as {@code context} (with an optional lookup key). */
    public void switchTo(TenantContext context, String lookup) {
        TenantContextHolder.set(context);
        TenantContextHolder.setLookup(lookup);
        reapply();
    }

    /** Runs {@code work} as {@code context} (with a lookup key), then restores the previous context. */
    public <T> T as(TenantContext context, String lookup, Supplier<T> work) {
        TenantContext previous = TenantContextHolder.current().orElse(null);
        String previousLookup = TenantContextHolder.lookup();
        switchTo(context, lookup);
        try {
            return work.get();
        } finally {
            TenantContextHolder.set(previous);
            TenantContextHolder.setLookup(previousLookup);
            reapply();
        }
    }

    private void reapply() {
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
            return; // the next connection taken will get the new context anyway
        }
        Connection connection = DataSourceUtils.getConnection(dataSource);
        try {
            TenantDataSource.apply(connection);
        } catch (SQLException e) {
            throw new IllegalStateException("could not apply the caller context", e);
        } finally {
            DataSourceUtils.releaseConnection(connection, dataSource);
        }
    }
}
