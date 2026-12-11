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

    @Column(name = "booking_token")
    private UUID bookingToken;

    @Column(name = "manage_hash", length = 64)
    private String legacyManageHash;

    @Column(name = "ticket_id")
    private UUID ticketId;

    @Column(name = "booked_service_name", length = 80)
    private String bookedServiceName;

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

    @Column(name = "expected_duration_minutes", nullable = false)
    private int expectedDurationMinutes = 30;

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

    /** Only a BOOKED appointment can be closed (served or no-show). */
    void close(AppointmentStatus outcome) {
        if (status != AppointmentStatus.BOOKED) {
            throw new IllegalStateException("only a booked appointment can be closed");
        }
        status = outcome;
    }

    int getExpectedDurationMinutes() { return expectedDurationMinutes; }

    void setExpectedDurationMinutes(int minutes) { expectedDurationMinutes = minutes; }

    UUID getTicketId() {
        return ticketId;
    }

    void linkTicket(UUID ticketId) {
        this.ticketId = ticketId;
    }

    String getBookedServiceName() {
        return bookedServiceName;
    }

    void setBookedServiceName(String name) {
        bookedServiceName = name;
    }

    void assignCitizen(String subject) {
        ownerSubject = subject;
    }

    /** The citizen who owns the booking (null for an anonymous booking with a private link). */
    String getOwnerSubject() {
        return ownerSubject;
    }

    UUID issueBookingToken() {
        bookingToken = UUID.randomUUID();
        return bookingToken;
    }

    public UUID getId() { return id; }
    public String getOrganizationId() { return organizationId; }
    public String getSiteId() { return siteId; }
    public Long getQueueId() { return queueId; }
    void reschedule(Instant startsAt, int duration) {
        this.startsAt = startsAt;
        this.expectedDurationMinutes = duration;
        this.reminderSentAt = null;
    }

    public Instant getStartsAt() { return startsAt; }
    public String getReason() { return reason; }
    public AppointmentStatus getStatus() { return status; }
    public Instant getCreatedAt() { return createdAt; }
}
