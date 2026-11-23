package ma.ensa.tiko.messaging;

import ma.ensa.tiko.context.TenantContext;

import java.util.Map;
import java.util.regex.Pattern;

/**
 * An action of queue-service or appointment-service for the organization's audit log: an
 * AuditRecorded event in the service's outbox, in the transaction of the action; platform-service
 * writes it to audit_log. Codes are stable (the screens translate them); the detail names
 * organization-level things only (a queue, a code, a period), never a customer.
 */
public class AuditTrail {

    static final Pattern CODE = Pattern.compile("[A-Z_]{1,48}");

    private final Outbox outbox;

    public AuditTrail(Outbox outbox) {
        this.outbox = outbox;
    }

    public void record(TenantContext caller, String code, String detail) {
        if (!CODE.matcher(code).matches()) {
            throw new IllegalArgumentException("not an audit code: " + code);
        }
        if (caller == null || !caller.hasOrganization()) {
            return; // an action without an organization has no organization audit log
        }
        String actor = caller.email() == null || caller.email().isBlank() ? caller.subject() : caller.email();
        outbox.add(EventTypes.AUDIT_RECORDED, 1, caller.organizationId(),
                Map.of("actor", actor == null ? "" : actor, "code", code, "detail", detail == null ? "" : detail));
    }
}
