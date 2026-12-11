package ma.ensa.queueservice.domain;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Every query here is filtered by row-level security: only the caller's organization and sites. */
public interface TicketRepository extends JpaRepository<Ticket, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from Ticket t where t.id = :id")
    Optional<Ticket> findByIdForUpdate(@Param("id") UUID id);

    List<Ticket> findByQueueIdAndStatusOrderByNumberAsc(Long queueId, TicketStatus status);

    Optional<Ticket> findFirstByQueueIdAndStatusOrderByNumberAsc(Long queueId, TicketStatus status);

    @Query("select t.queue.id from Ticket t where t.id = :id")
    Optional<Long> findQueueId(@Param("id") UUID id);

    Optional<Ticket> findByQueueIdAndWalkInRequestId(Long queueId, UUID walkInRequestId);

    List<Ticket> findTop100ByOwnerSubjectOrderByCreatedAtDesc(String ownerSubject);

    Optional<Ticket> findByAppointmentId(UUID appointmentId);

    interface TicketLocation {
        String getOrganizationId();
        String getSiteId();
    }

    Optional<TicketLocation> findLocationById(UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Ticket> findFirstForUpdateByQueueIdAndStatusOrderByNumberAsc(Long queueId, TicketStatus status);

    long countByQueueIdAndStatus(Long queueId, TicketStatus status);

    long countByStatus(TicketStatus status);

    List<Ticket> findByCreatedAtBetweenOrderByCreatedAtAsc(java.time.Instant from, java.time.Instant to);

    List<Ticket> findByQueueIdAndStatusInOrderByNumberAsc(Long queueId, List<TicketStatus> statuses);

    List<Ticket> findByStatusIn(List<TicketStatus> statuses);

    @Query(value = """
            SELECT count(*) FROM ticket other JOIN ticket mine ON mine.id=:ticketId
            WHERE other.queue_id=:queueId AND other.status='WAITING'
              AND (other.created_at - CASE WHEN other.appointment_id IS NULL THEN interval '0 seconds'
                  ELSE :prioritySeconds * interval '1 second' END, other.id)
                < (mine.created_at - CASE WHEN mine.appointment_id IS NULL THEN interval '0 seconds'
                  ELSE :prioritySeconds * interval '1 second' END, mine.id)
            """, nativeQuery = true)
    long countAhead(@Param("queueId") long queueId, @Param("ticketId") UUID ticketId,
                    @Param("prioritySeconds") long prioritySeconds);

    boolean existsByQueueId(Long queueId);

    Optional<Ticket> findFirstByAssignedCounterIdAndStatusIn(UUID assignedCounterId, List<TicketStatus> statuses);

    @Query(value = """
            SELECT * FROM ticket WHERE queue_id IN (:queueIds) AND status='WAITING'
              AND (appointment_id IS NULL OR queue_id NOT IN (:reservedForWalkIn))
            ORDER BY created_at - CASE WHEN appointment_id IS NULL THEN interval '0 seconds'
                ELSE :prioritySeconds * interval '1 second' END, id LIMIT 1
            """, nativeQuery = true)
    Optional<Ticket> nextEligible(@Param("queueIds") List<Long> queueIds, @Param("reservedForWalkIn") List<Long> reservedForWalkIn,
                                  @Param("prioritySeconds") long prioritySeconds);

    List<Ticket> findTop30ByServiceAgentSubjectAndStatusOrderByClosedAtDesc(String serviceAgentSubject, TicketStatus status);

    List<Ticket> findBySiteIdAndCreatedAtBetweenOrderByCreatedAtAsc(String siteId, java.time.Instant from, java.time.Instant to);

    List<Ticket> findAllByOrderByCreatedAtAsc();

    // people still ahead of a waiting ticket
    long countByQueueIdAndStatusAndNumberLessThan(Long queueId, TicketStatus status, int number);
}
