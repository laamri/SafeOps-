package ma.ensa.appointmentservice;

import ma.ensa.appointmentservice.booking.QueueDirectory;
import org.springframework.stereotype.Component;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * queue-service's answer for a public code, in the tests. "qr-a" and "qr-b" are queues of two
 * organizations, open every day 07:00-22:00 (15 minutes per customer); "qr-site-hours" has no
 * weekly hours (the site's hours apply). "DOWN" makes queue-service unreachable.
 */
@Component
public class FakeQueues implements QueueDirectory {

    public static final Map<String, Queue> QUEUES = new ConcurrentHashMap<>();
    public static volatile boolean down;

    public static void reset() {
        down = false;
        QUEUES.clear();
        List<Queue.Hours> everyDay = new ArrayList<>();
        for (int day = 1; day <= 7; day++) {
            everyDay.add(new Queue.Hours(day, LocalTime.of(7, 0), LocalTime.of(22, 0)));
        }
        QUEUES.put("qr-a", new Queue("org-a", "site-a", 1L, "Analyses", 15, everyDay));
        QUEUES.put("qr-b", new Queue("org-b", "site-b", 2L, "Accueil", 15, everyDay));
        QUEUES.put("qr-site-hours", new Queue("org-a", "site-a", 3L, "Retraits", 7, List.of()));
    }

    static {
        reset();
    }

    @Override
    public Queue byCode(String code) {
        if (down) {
            throw new Unavailable("queue-service down (test)");
        }
        return QUEUES.get(code);
    }
}
