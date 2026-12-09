package ma.ensa.tiko.context;

import java.time.LocalTime;

public record ResourceHours(LocalTime opensAt, LocalTime closesAt) {
    public boolean permits(LocalTime start, LocalTime end) {
        return !start.isBefore(opensAt) && start.isBefore(closesAt) && !end.isAfter(closesAt) && !end.isBefore(start);
    }
}
