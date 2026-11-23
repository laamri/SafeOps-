package ma.ensa.appointmentservice.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

/** Every query here is filtered by row-level security: only the caller's organization and sites. */
public interface AppointmentRepository extends JpaRepository<Appointment, UUID> {

    List<Appointment> findBySiteIdOrderByStartsAtAsc(String siteId);

    List<Appointment> findAllByOrderByStartsAtAsc();

    java.util.Optional<Appointment> findByManageHash(String manageHash);

    List<Appointment> findByQueueIdAndStatusAndStartsAtBetween(Long queueId, AppointmentStatus status, java.time.Instant from, java.time.Instant to);

    boolean existsByQueueIdAndStatusAndStartsAt(Long queueId, AppointmentStatus status, java.time.Instant startsAt);

    /** Active appointments of one e-mail address in the caller's organization (row-level security). */
    @org.springframework.data.jpa.repository.Query("select count(a) from Appointment a where a.status = 'BOOKED' and a.startsAt > :now and lower(a.customerEmail) = lower(:email)")
    long countActiveByEmail(@org.springframework.data.repository.query.Param("email") String email, @org.springframework.data.repository.query.Param("now") java.time.Instant now);

    /** Serializes bookings of one queue for the rest of the transaction: one customer per slot. */
    @org.springframework.data.jpa.repository.Query(value = "select 1 from pg_advisory_xact_lock(:queueId)", nativeQuery = true)
    Integer lockQueue(@org.springframework.data.repository.query.Param("queueId") long queueId);

    /** For the reminder job only (REMINDER_JOB context): booked, with an e-mail, not reminded yet, starting soon. */
    List<Appointment> findByStatusAndReminderSentAtIsNullAndCustomerEmailIsNotNullAndStartsAtBetween(
            AppointmentStatus status, java.time.Instant from, java.time.Instant to);
}
