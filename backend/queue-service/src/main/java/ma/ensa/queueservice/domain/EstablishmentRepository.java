package ma.ensa.queueservice.domain;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Every query here is filtered by row-level security: only the caller's organization and sites. */
public interface EstablishmentRepository extends JpaRepository<Establishment, String> {

    /**
     * Creates the anchor of a site on first use. Row-level security checks the new row: it must
     * belong to the caller's organization and to one of the caller's sites, otherwise PostgreSQL
     * refuses it (mapped to 403).
     */
    @Modifying
    @Query(value = """
            INSERT INTO establishment (id, site_id, organization_id, active) VALUES (:siteId, :siteId, :organizationId, true)
            ON CONFLICT (id) DO NOTHING""", nativeQuery = true)
    void createIfMissing(@Param("organizationId") String organizationId, @Param("siteId") String siteId);
}
