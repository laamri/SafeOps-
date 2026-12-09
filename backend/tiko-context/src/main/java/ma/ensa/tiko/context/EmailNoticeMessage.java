package ma.ensa.tiko.context;

import java.util.UUID;

public record EmailNoticeMessage(UUID id, String organizationId, String recipient, String subject, String body) {
    public static final String QUEUE = "tiko.notification.email";
    public static final String DEAD_LETTER_QUEUE = "tiko.notification.email.failed";
}
