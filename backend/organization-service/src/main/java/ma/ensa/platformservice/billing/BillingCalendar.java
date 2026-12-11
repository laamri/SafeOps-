package ma.ensa.platformservice.billing;

import ma.ensa.platformservice.config.PlatformProperties;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;

/**
 * The billing calendar. ONE source of time: the injected Clock, in Africa/Casablanca (see
 * PlatformConfiguration). Never the browser's clock, never a fixed UTC offset.
 * <ul>
 *     <li>the first month is charged pro rata, from the signup day to the end of the month;</li>
 *     <li>then a full month is due on the 1st (D);</li>
 *     <li>warning on D-2, PAST_DUE from D, suspended on D+3 (2 days of grace).</li>
 * </ul>
 */
@Component
public class BillingCalendar {

    private final Clock clock;
    private final PlatformProperties.Billing settings;

    public BillingCalendar(Clock clock, PlatformProperties properties) {
        this.clock = clock;
        this.settings = properties.billing();
    }

    public LocalDate today() {
        return LocalDate.now(clock);
    }

    public static LocalDate firstOfNextMonth(LocalDate day) {
        return day.with(TemporalAdjusters.firstDayOfNextMonth());
    }

    public static LocalDate lastOfMonth(LocalDate day) {
        return day.with(TemporalAdjusters.lastDayOfMonth());
    }

    /** Days charged from {@code from} to the end of its month, both included. */
    public static int remainingDays(LocalDate from) {
        return from.lengthOfMonth() - from.getDayOfMonth() + 1;
    }

    /** {@code monthly} pro rata for the rest of the month from {@code from}; null stays null (price not decided). */
    public static Integer prorata(Integer monthly, LocalDate from) {
        if (monthly == null) {
            return null;
        }
        return Math.toIntExact(Math.round((double) monthly * remainingDays(from) / from.lengthOfMonth()));
    }

    /** The day the warning e-mail goes: D - warningDays. */
    public LocalDate warningDay(LocalDate due) {
        return due.minusDays(settings.warningDays());
    }

    /** The last day of grace: D + graceDays (still PAST_DUE that day, suspended the next). */
    public LocalDate lastGraceDay(LocalDate due) {
        return due.plusDays(settings.graceDays());
    }

    public LocalDate purgeDay(LocalDate cancelledOn) {
        return cancelledOn.plusDays(settings.purgeDays());
    }
}
