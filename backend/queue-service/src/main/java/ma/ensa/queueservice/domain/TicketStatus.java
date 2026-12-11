package ma.ensa.queueservice.domain;

public enum TicketStatus {
    WAITING,
    // an agent called it to a counter
    CALLED,
    IN_SERVICE,
    SERVED,
    NO_SHOW,
    CANCELLED
}
