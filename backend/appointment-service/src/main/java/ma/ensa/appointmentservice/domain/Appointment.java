package ma.ensa.appointmentservice.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * A booked time slot at a site. Rows are created by the public booking flow (step 2B); staff
 * close them here. organization_id + site_id drive row-level security.
 */
@Entity
@Table(name = "appointment")
public class Appointment {

    @Id
    private UUID id;

    // legacy: customers have no account any more; null for new appointments
    @Column(name = "owner_subject", length = 255)
    private String ownerSubject;

    @Column(name = "establishment_id", nullable = false, length = 128)
    private String establishmentId;

    @Column(name = "organization_id", nullable = false, length = 64)
    private String organizationId;

    @Column(name = "site_id", nullable = false, length = 128)
    private String siteId;

    @Column(name = "queue_id", nullable = false)
    private Long queueId;

    @Column(name = "starts_at", nullable = false)
    private Instant startsAt;

    @Column(nullable = false, length = 500)
    private String reason;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private AppointmentStatus status;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "customer_name", length = 120)
    private String customerName;

    @Column(name = "customer_email", length = 254)
    private String customerEmail;

    @Column(name = "reminder_sent_at")
    private Instant reminderSentAt;

    /** SHA-256 of the token in the customer's management link (public booking only). */
    @Column(name = "manage_hash", length = 64)
    private String manageHash;

    /** The public code of the queue it was booked through (public booking only). */
    @Column(name = "queue_code", length = 32)
    private String queueCode;

    protected Appointment() {
    }

    /** Booked by staff for a customer. The site is the establishment (one row per site). */
    public Appointment(String organizationId, String siteId, Long queueId, Instant startsAt, String reason, String customerName) {
        this.id = UUID.randomUUID();
        this.organizationId = organizationId;
        this.siteId = siteId;
        this.establishmentId = siteId;
        this.queueId = queueId;
        this.startsAt = startsAt;
        this.reason = reason;
        this.customerName = customerName;
        this.status = AppointmentStatus.BOOKED;
        this.createdAt = Instant.now();
    }

    public String getCustomerName() { return customerName; }
    public String getCustomerEmail() { return customerEmail; }
    public Instant getReminderSentAt() { return reminderSentAt; }

    public void setCustomerEmail(String email) {
        this.customerEmail = email;
    }

    public void markReminded(Instant at) {
        this.reminderSentAt = at;
    }

    public String getManageHash() { return manageHash; }
    public String getQueueCode() { return queueCode; }

    /** Booked by a customer on the public page: only the hash of the management token is kept. */
    public void bookedPublicly(String manageHash, String queueCode) {
        this.manageHash = manageHash;
        this.queueCode = queueCode;
    }

    /** The customer cancels from the link: only a BOOKED appointment. */
    public void cancel() {
        if (status != AppointmentStatus.BOOKED) {
            throw new IllegalStateException("only a booked appointment can be cancelled");
        }
        status = AppointmentStatus.CANCELLED;
    }

    /** The customer moves it from the link: a new time, and the reminder will be sent again. */
    public void moveTo(Instant newStart) {
        if (status != AppointmentStatus.BOOKED) {
            throw new IllegalStateException("only a booked appointment can be moved");
        }
        this.startsAt = newStart;
        this.reminderSentAt = null;
    }

    /** Only a BOOKED appointment can be closed (served or no-show). */
    void close(AppointmentStatus outcome) {
        if (status != AppointmentStatus.BOOKED) {
            throw new IllegalStateException("only a booked appointment can be closed");
        }
        status = outcome;
    }

    public UUID getId() { return id; }
    public String getOrganizationId() { return organizationId; }
    public String getSiteId() { return siteId; }
    public Long getQueueId() { return queueId; }
    public Instant getStartsAt() { return startsAt; }
    public String getReason() { return reason; }
    public AppointmentStatus getStatus() { return status; }
    public Instant getCreatedAt() { return createdAt; }
}
