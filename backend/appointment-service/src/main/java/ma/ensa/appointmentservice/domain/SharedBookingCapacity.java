package ma.ensa.appointmentservice.domain;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class SharedBookingCapacity {
    private SharedBookingCapacity() {}

    record Booking(Long queueId, SlotCapacity.Window window, java.util.UUID id) {
        Booking(Long queueId, SlotCapacity.Window window) { this(queueId, window, null); }
        boolean overlaps(Booking other) {
            return window.start().isBefore(other.window.end()) && other.window.start().isBefore(window.end());
        }
    }

    static boolean fits(List<BookingQueueClient.CapacityStation> stations, List<Booking> reservations, Booking candidate) {
        if (stations.isEmpty()) return reservations.stream().noneMatch(candidate::overlaps);
        var configuredQueues = stations.stream().flatMap(station -> station.queueIds().stream())
                .collect(java.util.stream.Collectors.toSet());
        if (!configuredQueues.contains(candidate.queueId())) return false;
        var group = new ArrayList<Booking>();
        group.add(candidate);
        var others = new ArrayList<>(reservations.stream().filter(row -> configuredQueues.contains(row.queueId())).toList());
        for (int index = 0; index < group.size(); index++) {
            var pivot = group.get(index);
            for (var iterator = others.iterator(); iterator.hasNext();) {
                var booking = iterator.next();
                if (pivot.overlaps(booking)) {
                    group.add(booking);
                    iterator.remove();
                }
            }
        }
        var ordered = group.stream().sorted(Comparator.comparing(booking -> booking.window().start())).toList();
        return assign(stations, ordered, 0, new java.time.Instant[stations.size()], new int[]{100_000});
    }

    private static boolean permits(BookingQueueClient.CapacityStation station, Booking booking) {
        if (!station.queueIds().contains(booking.queueId())) return false;
        if (station.opensAt() == null) return true;
        var zone = java.time.ZoneId.of("Africa/Casablanca");
        var start = booking.window().start().atZone(zone);
        var end = booking.window().end().atZone(zone);
        return start.toLocalDate().equals(end.toLocalDate())
                && new ma.ensa.tiko.context.ResourceHours(station.opensAt(), station.closesAt()).permits(start.toLocalTime(), end.toLocalTime());
    }

    private static boolean assign(List<BookingQueueClient.CapacityStation> stations, List<Booking> bookings,
                                  int index, java.time.Instant[] lastEnd, int[] remaining) {
        if (index == bookings.size()) return true;
        if (--remaining[0] < 0) return false;
        var booking = bookings.get(index);
        for (int i = 0; i < stations.size(); i++) {
            var previous = lastEnd[i];
            if (!permits(stations.get(i), booking)
                    || (previous != null && previous.isAfter(booking.window().start()))) continue;
            lastEnd[i] = booking.window().end();
            if (assign(stations, bookings, index + 1, lastEnd, remaining)) return true;
            lastEnd[i] = previous;
        }
        return false;
    }
}
