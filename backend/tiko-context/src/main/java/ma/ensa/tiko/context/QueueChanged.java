package ma.ensa.tiko.context;

import java.util.UUID;

/** Invalidation only. Clients obtain their authorized snapshot through REST. */
public record QueueChanged(int version, UUID id, String organizationId, Long queueId, UUID ticketId) {
    public static final String EXCHANGE = "tiko.events";
    public static final String KEY = "queue.changed.v1";
    public static final String QUEUE = "tiko.notification.queue-changes";
    public static final String FAILED = QUEUE + ".failed";
}
