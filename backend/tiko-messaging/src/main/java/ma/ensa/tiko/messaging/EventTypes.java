package ma.ensa.tiko.messaging;

/**
 * The event catalog (docs/MESSAGING.md describes each one). The routing key of an event is its
 * type. A new version of a payload gets a new version number, never a changed meaning.
 */
public final class EventTypes {

    /** platform-service: an e-mail was written to email_outbox and is to be delivered. {emailId} */
    public static final String EMAIL_QUEUED = "EmailQueued";
    /** queue / appointment service, version 2: an e-mail to a customer. {recipient, template, params} - the only personal data in transit. */
    public static final String EMAIL_REQUESTED = "EmailRequested";
    /** platform-service: purge a cancelled organization's data. {} (the organization is the envelope's) */
    public static final String ORGANIZATION_PURGE_REQUESTED = "OrganizationPurgeRequested";
    /** queue / appointment service: done. {service, deleted: {table: rows}} */
    public static final String ORGANIZATION_PURGED = "OrganizationPurged";
    /** queue / appointment service: an action for the organization's audit log. {actor, code, detail} */
    public static final String AUDIT_RECORDED = "AuditRecorded";
    /** platform-service, for an accounting connector (Odoo): an invoice was issued. */
    public static final String INVOICE_ISSUED = "InvoiceIssued";
    /** platform-service, for an accounting connector (Odoo): a payment was recorded against invoices. */
    public static final String PAYMENT_RECORDED = "PaymentRecorded";

    private EventTypes() {
    }
}
