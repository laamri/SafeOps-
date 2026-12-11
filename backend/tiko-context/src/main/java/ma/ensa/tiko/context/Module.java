package ma.ensa.tiko.context;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Every endpoint declares the plan module it needs, or {@link #NONE}. Enforced by
 * {@link ModuleInterceptor} before the handler runs (403 MODULE_LOCKED); each service has an
 * endpoint-discovery test that fails when an endpoint declares nothing.
 * <p>
 * Never locked, on any plan: isolation, audit recording, billing, the public page, ticket
 * tracking, and the full export before cancellation.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Module {

    String NONE = "NONE";

    String MANAGER_ROLE = "MANAGER_ROLE";
    String TICKET_TRANSFER = "TICKET_TRANSFER";
    String BRANDING = "BRANDING";
    String EXPORT = "EXPORT";
    String REMINDERS = "REMINDERS";
    String FULL_STATS = "FULL_STATS";
    String AUDIT = "AUDIT";

    /** The module, or NONE. */
    String value();
}
