package ma.ensa.queueservice.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Entity
@Table(indexes = {
        @Index(columnList = "ownerSubject"),
        @Index(columnList = "queue_id, status"),
        @Index(columnList = "organization_id, queue_id, status")
})
public class Ticket {

    @Id
    private UUID id;

    @Column(name = "appointment_id")
    private UUID appointmentId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    private ServiceQueue queue;

    @Column(name = "organization_id", length = 64, nullable = false)
    private String organizationId;

    @Column(name = "site_id", length = 64, nullable = false)
    private String siteId;

    private int number;
    private String code;
    // legacy: customers have no account any more; always null for new tickets
    private String ownerSubject;
    private String ownerName;

    @Enumerated(EnumType.STRING)
    private TicketStatus status;

    private String customerEmail;
    private boolean soonNotified;
    private Long transferredFrom;

    private Instant createdAt;
    private Instant calledAt;
    private Instant serviceStartedAt;
    private String serviceAgentSubject;
    private UUID assignedCounterId;
    private String assignedCounterName;
    private String reservedAgentSubject;
    private Instant callExpiresAt;
    private UUID walkInRequestId;
    private Instant closedAt;
    private Instant departedAt;

    protected Ticket() {
    }

    /** A ticket belongs to the organization and site of its queue (also enforced by a foreign key). */
    public Ticket(ServiceQueue queue, int number, String ownerName) {
        this(queue, number, ownerName, queue.getPrefix());
    }

    Ticket(ServiceQueue queue, int number, String ownerName, String prefix) {
        this.id = UUID.randomUUID();
        this.queue = queue;
        this.organizationId = queue.getOrganizationId();
        this.siteId = queue.getSiteId();
        this.number = number;
        this.code = "%s-%03d".formatted(prefix, number);
        this.ownerName = ownerName;
        this.status = TicketStatus.WAITING;
        this.createdAt = Instant.now();
    }

    public boolean isActive() {
        return status == TicketStatus.WAITING || status == TicketStatus.CALLED || status == TicketStatus.IN_SERVICE;
    }

    /** Moves to another queue (TICKET_TRANSFER module): last in line there, with that queue's next number. */
    public void transferTo(ServiceQueue target, int newNumber) {
        if (status != TicketStatus.WAITING && status != TicketStatus.CALLED) {
            throw new TicketTransitionException(code, status, TicketStatus.WAITING);
        }
        this.transferredFrom = queue.getId();
        this.queue = target;
        this.organizationId = target.getOrganizationId();
        this.siteId = target.getSiteId();
        this.number = newNumber;
        this.code = "%s-%03d".formatted(target.getPrefix(), newNumber);
        this.status = TicketStatus.WAITING;
        this.calledAt = null;
        this.assignedCounterId = null;
        this.assignedCounterName = null;
        this.reservedAgentSubject = null;
        this.callExpiresAt = null;
        this.soonNotified = false;
    }

    void assignCitizen(String subject) { this.ownerSubject = subject; }

    void identifyWalkIn(UUID requestId) { walkInRequestId = requestId; }

    void linkAppointment(UUID appointmentId) {
        this.appointmentId = appointmentId;
    }

    public void setCustomerEmail(String email) {
        this.customerEmail = email;
    }

    public void markSoonNotified() {
        this.soonNotified = true;
    }

    public void call() { call(null, null); }

    void call(UUID counterId, String counterName) {
        reserve(counterId, counterName, null, null);
    }

    void reserve(UUID counterId, String counterName, String agent, Instant expiresAt) {
        moveTo(TicketStatus.WAITING, TicketStatus.CALLED);
        calledAt = Instant.now();
        assignedCounterId = counterId;
        assignedCounterName = counterName;
        reservedAgentSubject = agent;
        callExpiresAt = expiresAt;
    }

    public void cancel() {
        moveTo(TicketStatus.WAITING, TicketStatus.CANCELLED);
        closedAt = Instant.now();
    }

    boolean canBeStartedBy(String subject) {
        return reservedAgentSubject == null || reservedAgentSubject.equals(subject);
    }

    boolean callExpired(Instant now) {
        return status == TicketStatus.CALLED && callExpiresAt != null && !callExpiresAt.isAfter(now);
    }

    public Instant getCallExpiresAt() { return callExpiresAt; }

    public void startService(String agentSubject) {
        moveTo(TicketStatus.CALLED, TicketStatus.IN_SERVICE);
        serviceStartedAt = Instant.now();
        serviceAgentSubject = agentSubject;
    }

    boolean canBeCompletedBy(String agentSubject) {
        // Tickets already in service before V15 have no recorded agent.
        return serviceAgentSubject == null || serviceAgentSubject.equals(agentSubject);
    }

    public void serve() {
        moveTo(TicketStatus.IN_SERVICE, TicketStatus.SERVED);
        closedAt = Instant.now();
    }

    public void noShow() {
        moveTo(TicketStatus.CALLED, TicketStatus.NO_SHOW);
        closedAt = Instant.now();
    }

    public void confirmDeparture() {
        if (status != TicketStatus.SERVED) {
            throw new TicketTransitionException(code, status, TicketStatus.SERVED);
        }
        if (departedAt == null) {
            departedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        }
    }

    private void moveTo(TicketStatus required, TicketStatus next) {
        if (status != required) {
            throw new TicketTransitionException(code, status, next);
        }
        status = next;
    }

    UUID getAssignedCounterId() { return assignedCounterId; }
    String getCounterName() { return assignedCounterName != null ? assignedCounterName : queue.getCounter(); }

    public UUID getId() { return id; }
    public ServiceQueue getQueue() { return queue; }
    public String getOrganizationId() { return organizationId; }
    public String getSiteId() { return siteId; }
    public int getNumber() { return number; }
    public String getCode() { return code; }
    public String getOwnerName() { return ownerName; }
    public TicketStatus getStatus() { return status; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getCalledAt() { return calledAt; }
    public Instant getServiceStartedAt() { return serviceStartedAt; }
    public Instant getDepartedAt() { return departedAt; }
    public Instant getClosedAt() { return closedAt; }
    public String getCustomerEmail() { return customerEmail; }
    public boolean isSoonNotified() { return soonNotified; }
    public Long getTransferredFrom() { return transferredFrom; }
}
