package ma.ensa.tiko.context;

import java.time.Instant;

/** A queue snapshot with no citizen, ticket, site or organization identifiers. */
public record WaitEstimateRequest(long ahead, int averageMinutes, Instant serviceStartedAt, Instant capturedAt) {
    public static final String PATH = "/internal/estimation/wait";

    public long calculate() {
        return WaitEstimation.minutes(ahead, averageMinutes, serviceStartedAt, capturedAt);
    }

    public record Result(long minutes) {}
}
