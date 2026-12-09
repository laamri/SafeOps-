package ma.ensa.tiko.context;

import java.util.List;

/**
 * The database role of the outbox relays (e-mail notices, queue change events). The outbox tables
 * are under forced row-level security: a request may only add rows; this role reads and removes them.
 */
public final class OutboxRelay {
    public static final TenantContext CONTEXT = new TenantContext("outbox-relay", "", "", "", "OUTBOX_RELAY", List.of(), false);

    private OutboxRelay() { }
}
