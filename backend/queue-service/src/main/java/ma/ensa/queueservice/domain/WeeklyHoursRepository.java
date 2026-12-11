package ma.ensa.queueservice.domain;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

/** Every query here is filtered by row-level security: only the caller's organization and sites. */
public interface WeeklyHoursRepository extends JpaRepository<WeeklyHours, Long> {

    List<WeeklyHours> findBySiteIdOrderByDayOfWeekAscOpensAtAsc(String siteId);

    @Modifying
    @Query("delete from WeeklyHours h where h.siteId = :siteId")
    void deleteBySiteId(@Param("siteId") String siteId);
}
