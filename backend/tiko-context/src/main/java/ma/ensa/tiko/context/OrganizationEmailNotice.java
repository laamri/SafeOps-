package ma.ensa.tiko.context;

/** An operational e-mail to queue after the triggering business transaction commits. */
public record OrganizationEmailNotice(String organizationId, String recipient, String subject, String body) {}
