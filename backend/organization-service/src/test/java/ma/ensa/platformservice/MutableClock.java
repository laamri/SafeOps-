package ma.ensa.platformservice;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;

/** A fixed clock the tests move by hand (one source of time, Africa/Casablanca). */
public class MutableClock extends Clock {

    private volatile Instant now;
    private final ZoneId zone;

    public MutableClock(Instant now, ZoneId zone) {
        this.now = now;
        this.zone = zone;
    }

    public void set(Instant instant) {
        this.now = instant;
    }

    /** Noon in Casablanca on that day. */
    public void setDay(String isoDay) {
        this.now = java.time.LocalDate.parse(isoDay).atTime(12, 0).atZone(zone).toInstant();
    }

    @Override
    public ZoneId getZone() {
        return zone;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        return new MutableClock(now, zone);
    }

    @Override
    public Instant instant() {
        return now;
    }
}
