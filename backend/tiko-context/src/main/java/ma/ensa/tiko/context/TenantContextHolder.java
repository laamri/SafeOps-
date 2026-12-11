package ma.ensa.tiko.context;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * The caller context of the current thread. Set by {@link TenantContextFilter} for each request;
 * read by {@link TenantDataSource} each time a database connection is taken.
 * <p>
 * {@code lookup} is a single narrow extra key some policies accept besides the organization
 * (for example the hash of a secret token being redeemed). It is empty in normal requests.
 */
public final class TenantContextHolder {

    private static final ThreadLocal<TenantContext> CONTEXT = new ThreadLocal<>();
    private static final ThreadLocal<String> LOOKUP = new ThreadLocal<>();

    private TenantContextHolder() {
    }

    public static Optional<TenantContext> current() {
        return Optional.ofNullable(CONTEXT.get());
    }

    /** The caller, or 401 when the request carried none (public paths have no caller). */
    public static TenantContext require() {
        TenantContext context = CONTEXT.get();
        if (context == null) {
            throw new TenantAccessException(401, "UNAUTHENTICATED");
        }
        return context;
    }

    public static String lookup() {
        String value = LOOKUP.get();
        return value == null ? "" : value;
    }

    public static void set(TenantContext context) {
        CONTEXT.set(context);
    }

    public static void setLookup(String lookup) {
        LOOKUP.set(lookup);
    }

    public static void clear() {
        CONTEXT.remove();
        LOOKUP.remove();
    }

    /** Runs {@code work} as {@code context}, then restores what was there. */
    public static <T> T runAs(TenantContext context, String lookup, Supplier<T> work) {
        TenantContext previous = CONTEXT.get();
        String previousLookup = LOOKUP.get();
        CONTEXT.set(context);
        LOOKUP.set(lookup);
        try {
            return work.get();
        } finally {
            CONTEXT.set(previous);
            LOOKUP.set(previousLookup);
        }
    }
}
