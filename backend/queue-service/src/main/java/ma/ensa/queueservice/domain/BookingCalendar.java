package ma.ensa.queueservice.domain;

import ma.ensa.queueservice.web.Views.WeeklyHoursView;
import ma.ensa.tiko.context.QueueServicePolicy;

import java.util.List;
import java.util.stream.IntStream;

final class BookingCalendar {
    private BookingCalendar() {}

    private static List<WeeklyHoursView> intersect(List<WeeklyHoursView> intervals, QueueServicePolicy policy) {
        if (!policy.customHours()) return intervals;
        var opens = java.time.LocalTime.parse(policy.opensAt());
        var closes = java.time.LocalTime.parse(policy.closesAt());
        return intervals.stream().flatMap(interval -> {
            var start = java.time.LocalTime.parse(interval.opensAt());
            var end = java.time.LocalTime.parse(interval.closesAt());
            if (start.isBefore(opens)) start = opens;
            if (end.isAfter(closes)) end = closes;
            return start.isBefore(end) ? java.util.stream.Stream.of(new WeeklyHoursView(interval.dayOfWeek(), start.toString(), end.toString()))
                    : java.util.stream.Stream.empty();
        }).toList();
    }

    static List<WeeklyHoursView> effectiveHours(List<WeeklyHoursView> intervals, boolean configured, QueueServicePolicy policy) {
        if (configured || !intervals.isEmpty()) return intersect(intervals, policy);
        String opensAt = policy.opensAt() == null ? "09:00" : policy.opensAt();
        String closesAt = policy.closesAt() == null ? "17:00" : policy.closesAt();
        return IntStream.rangeClosed(1, 5).mapToObj(day -> new WeeklyHoursView(day, opensAt, closesAt)).toList();
    }
}
