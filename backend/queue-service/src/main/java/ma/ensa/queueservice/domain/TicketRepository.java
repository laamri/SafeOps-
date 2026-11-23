package ma.ensa.queueservice.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Every query here is filtered by row-level security: only the caller's organization and sites. */
public interface TicketRepository extends JpaRepository<Ticket, UUID> {

    List<Ticket> findByQueueIdAndStatusOrderByNumberAsc(Long queueId, TicketStatus status);

    Optional<Ticket> findFirstByQueueIdAndStatusOrderByNumberAsc(Long queueId, TicketStatus status);

    long countByQueueIdAndStatus(Long queueId, TicketStatus status);

    Optional<Ticket> findByTrackingHash(String trackingHash);

    long countByQueueIdAndDeviceHashAndStatusIn(Long queueId, String deviceHash, java.util.Collection<TicketStatus> statuses);

    boolean existsByQueueId(Long queueId);

    List<Ticket> findBySiteIdAndCreatedAtBetweenOrderByCreatedAtAsc(String siteId, java.time.Instant from, java.time.Instant to);

    List<Ticket> findAllByOrderByCreatedAtAsc();

    // people still ahead of a waiting ticket
    long countByQueueIdAndStatusAndNumberLessThan(Long queueId, TicketStatus status, int number);
}
