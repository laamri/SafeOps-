package ma.ensa.queueservice.domain;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

/** Every query here is filtered by row-level security: only the caller's organization and sites. */
public interface ServiceQueueRepository extends JpaRepository<ServiceQueue, Long> {

    Optional<ServiceQueue> findByOrganizationIdAndServiceDefinitionId(String organizationId, java.util.UUID serviceDefinitionId);

    List<ServiceQueue> findBySiteIdOrderByIdAsc(String siteId);

    /** Visible only when tiko.lookup is this code (policy public_lookup) or to the site's staff. */
    Optional<ServiceQueue> findByPublicCode(String publicCode);

    java.util.List<ServiceQueue> findByOrganizationIdOrderByNameAscIdAsc(String organizationId);

    // ticket numbers come from the queue row: two tickets taken at the same time must not both
    // read the same lastNumber
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select q from ServiceQueue q where q.id = :id")
    Optional<ServiceQueue> findByIdForUpdate(@Param("id") Long id);
}
