package ma.ensa.tiko.context;

import java.util.List;
import java.util.UUID;

public record QueueServicePolicy(String name, String prefix, Integer durationMinutes, boolean active,
                                 boolean appointmentEnabled, boolean walkInEnabled, String opensAt, String closesAt,
                                 String color, List<Station> stations, boolean configuredCounters, boolean customHours) {
    public record Station(UUID id, String name, boolean active, boolean maintenance) {}

    public QueueServicePolicy(String name, String prefix, Integer durationMinutes, boolean active,
                              boolean appointmentEnabled, boolean walkInEnabled) {
        this(name, prefix, durationMinutes, active, appointmentEnabled, walkInEnabled, null, null, null, List.of(), false, false);
    }

    public QueueServicePolicy(String name, String prefix, Integer durationMinutes, boolean active,
                              boolean appointmentEnabled, boolean walkInEnabled, String opensAt, String closesAt,
                              String color, List<Station> stations, boolean configuredCounters) {
        this(name, prefix, durationMinutes, active, appointmentEnabled, walkInEnabled, opensAt, closesAt, color, stations, configuredCounters, false);
    }

    public QueueServicePolicy {
        stations = stations == null ? List.of() : List.copyOf(stations);
    }
    public static QueueServicePolicy legacy() {
        return new QueueServicePolicy(null, null, null, true, true, true);
    }

    public String nameOr(String original) { return name == null ? original : name; }
}
