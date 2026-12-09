package ma.ensa.tiko.context;

import java.time.Duration;
import java.time.Instant;

/** Estimates a single queue's wait from the tickets ahead and the current service. */
public final class WaitEstimation {

    private WaitEstimation() {}

    public static long minutes(long ahead, int averageMinutes, Instant calledAt, Instant now) {
        long elapsed = calledAt == null ? 0 : Math.max(0, Duration.between(calledAt, now).toMinutes());
        long remaining = calledAt == null ? 0 : Math.max(0, averageMinutes - elapsed);
        return ahead * averageMinutes + remaining;
    }
}
