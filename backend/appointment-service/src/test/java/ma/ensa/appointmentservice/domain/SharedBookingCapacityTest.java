package ma.ensa.appointmentservice.domain;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class SharedBookingCapacityTest {
    private final Instant start = Instant.parse("2026-12-01T09:00:00Z");

    @Test
    void aSharedCounterCannotBeBookedTwiceForDifferentServices() {
        assertThat(SharedBookingCapacity.fits(List.of(counter(1L, 2L)), List.of(booking(1L, 0, 15)), booking(2L, 0, 15))).isFalse();
        assertThat(SharedBookingCapacity.fits(List.of(counter(1L, 2L)), List.of(booking(1L, 0, 15)), booking(2L, 15, 15))).isTrue();
    }

    @Test
    void findsAFeasibleAssignmentAcrossSpecializedAndSharedCounters() {
        var counters = List.of(counter(1L, 2L), counter(1L));
        assertThat(SharedBookingCapacity.fits(counters, List.of(booking(1L, 0, 30)), booking(2L, 10, 15))).isTrue();
        assertThat(SharedBookingCapacity.fits(counters, List.of(booking(1L, 0, 30), booking(2L, 10, 20)), booking(2L, 20, 10))).isFalse();
    }

    private SharedBookingCapacity.Booking booking(long queueId, long offset, long duration) {
        return new SharedBookingCapacity.Booking(queueId,
                new SlotCapacity.Window(start.plusSeconds(offset * 60), start.plusSeconds((offset + duration) * 60)));
    }

    private static BookingQueueClient.CapacityStation counter(Long... queues) {
        return new BookingQueueClient.CapacityStation(UUID.randomUUID(), List.of(queues));
    }
}
