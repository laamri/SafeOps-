package ma.ensa.appointmentservice.domain;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Every query here is filtered by row-level security: only the caller's organization and sites. */
public interface AppointmentRepository extends JpaRepository<Appointment, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Appointment a where a.id = :id")
    Optional<Appointment> findByIdForUpdate(@Param("id") UUID id);

    interface BookingLocation {
        UUID getId();
        String getOrganizationId();
        String getSiteId();
    }

    Optional<BookingLocation> findLocationById(UUID id);

    Optional<BookingLocation> findLocationByBookingToken(UUID bookingToken);

    Optional<BookingLocation> findLocationByLegacyManageHash(String hash);

    Optional<BookingLocation> findLocationByIdAndOwnerSubject(UUID id, String ownerSubject);

    List<Appointment> findByOwnerSubjectOrderByStartsAtDesc(String ownerSubject);

    List<Appointment> findByQueueIdAndStatusAndStartsAtGreaterThanEqualAndStartsAtLessThan(
            Long queueId, AppointmentStatus status, java.time.Instant from, java.time.Instant to);

    List<Appointment> findByStatusAndStartsAtGreaterThanEqualAndStartsAtLessThan(
            AppointmentStatus status, java.time.Instant from, java.time.Instant to);

    List<Appointment> findBySiteIdOrderByStartsAtAsc(String siteId);

    List<Appointment> findAllByOrderByStartsAtAsc();

    /** For the reminder job only (REMINDER_JOB context): booked, with an e-mail, not reminded yet, starting soon. */
    List<Appointment> findByStatusAndReminderSentAtIsNullAndCustomerEmailIsNotNullAndStartsAtBetween(
            AppointmentStatus status, java.time.Instant from, java.time.Instant to);
}
