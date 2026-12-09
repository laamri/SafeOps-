package ma.ensa.appointmentservice.domain;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;

@Component
public class SlotCapacity {
    static final long SLOT_SECONDS = 30 * 60;

    private final AppointmentRepository appointments;
    private final JdbcTemplate jdbc;
    private final ma.ensa.tiko.context.TenantDatabase tenants;

    public SlotCapacity(AppointmentRepository appointments, JdbcTemplate jdbc, ma.ensa.tiko.context.TenantDatabase tenants) {
        this.appointments = appointments;
        this.jdbc = jdbc;
        this.tenants = tenants;
    }

    static Instant slotAt(Instant time) {
        return Instant.ofEpochSecond(Math.floorDiv(time.getEpochSecond(), SLOT_SECONDS) * SLOT_SECONDS);
    }

    record Window(Instant start, Instant end) {
        boolean overlaps(Instant candidate, int minutes) {
            return start.isBefore(candidate.plusSeconds(minutes * 60L)) && candidate.isBefore(end);
        }
    }

    List<SharedBookingCapacity.Booking> workload(BookingQueueClient.BookingQueue queue, Instant from, Instant to) {
        if (queue.capacity().isEmpty()) {
            return appointments.findByQueueIdAndStatusAndStartsAtGreaterThanEqualAndStartsAtLessThan(
                    queue.id(), AppointmentStatus.BOOKED, from.minusSeconds(240 * 60L), to)
                    .stream().map(SlotCapacity::capacityBooking).toList();
        }
        var scope = new ma.ensa.tiko.context.TenantContext("appointment-service", "", queue.organizationId(), "",
                "CAPACITY_READER", List.of(), true);
        return tenants.as(scope, "", () -> appointments.findByStatusAndStartsAtGreaterThanEqualAndStartsAtLessThan(
                        AppointmentStatus.BOOKED, from.minusSeconds(240 * 60L), to).stream()
                .map(SlotCapacity::capacityBooking)
                .toList());
    }

    private static SharedBookingCapacity.Booking capacityBooking(Appointment row) {
        return new SharedBookingCapacity.Booking(row.getQueueId(), new Window(row.getStartsAt(),
                row.getStartsAt().plusSeconds(row.getExpectedDurationMinutes() * 60L)), row.getId());
    }

    boolean canFit(BookingQueueClient.BookingQueue queue, List<SharedBookingCapacity.Booking> booked, Instant startsAt) {
        var candidate = new SharedBookingCapacity.Booking(queue.id(),
                new Window(startsAt, startsAt.plusSeconds(queue.duration() * 60L)));
        return SharedBookingCapacity.fits(queue.capacity(), booked, candidate);
    }

    void reserve(BookingQueueClient.BookingQueue queue, Instant startsAt) { reserve(queue, startsAt, null); }

    void reserve(BookingQueueClient.BookingQueue queue, Instant startsAt, java.util.UUID exclude) {
        jdbc.query("select pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> {}, queue.organizationId());
        var day = startsAt.atZone(java.time.ZoneId.of("Africa/Casablanca")).toLocalDate();
        var zone = java.time.ZoneId.of("Africa/Casablanca");
        var bookings = workload(queue, day.atStartOfDay(zone).toInstant(), day.plusDays(1).atStartOfDay(zone).toInstant());
        if (!canFit(queue, bookings.stream().filter(booking -> exclude == null || !exclude.equals(booking.id())).toList(), startsAt)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "SLOT_UNAVAILABLE");
        }
    }

}
