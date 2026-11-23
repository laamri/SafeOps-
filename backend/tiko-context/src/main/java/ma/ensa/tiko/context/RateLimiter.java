package ma.ensa.tiko.context;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Fixed-window counters for the public endpoints (customers have no account): per client IP, per
 * queue, per e-mail. In memory, per service instance: with several instances the effective limit
 * is multiplied by their number (a shared store comes with the deployment phase).
 */
public class RateLimiter {

    private record Window(long start, AtomicInteger count) {
    }

    private final Clock clock;
    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    public RateLimiter(Clock clock) {
        this.clock = clock;
    }

    /** One more use of {@code key}; false when {@code limit} uses were already counted in the current window. */
    public boolean tryAcquire(String key, int limit, Duration window) {
        long now = clock.millis();
        long length = window.toMillis();
        Window current = windows.compute(key, (k, w) -> w == null || now - w.start() >= length ? new Window(now, new AtomicInteger()) : w);
        boolean allowed = current.count().incrementAndGet() <= limit;
        if (windows.size() > 50_000) {
            // forget the windows that are over (the map must not grow with every IP ever seen)
            windows.entrySet().removeIf(e -> now - e.getValue().start() >= Duration.ofHours(1).toMillis());
        }
        return allowed;
    }

    /** Tests and a restart only. */
    public void clear() {
        windows.clear();
    }
}
