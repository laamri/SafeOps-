package ma.ensa.queueservice.domain;

import ma.ensa.queueservice.web.Views.WeeklyHoursView;
import ma.ensa.tiko.context.QueueServicePolicy;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class BookingCalendarTest {
    private final QueueServicePolicy policy = new QueueServicePolicy("Accueil", "A", 15, true, true, true,
            "10:00", "17:30", null, List.of(), false);

    @Test
    void inheritsTenantHoursOnWeekdaysWhenNoScheduleExists() {
        var result = BookingCalendar.effectiveHours(List.of(), false, policy);
        assertThat(result).extracting(WeeklyHoursView::dayOfWeek).containsExactly(1, 2, 3, 4, 5);
        assertThat(result).allMatch(hours -> hours.opensAt().equals("10:00") && hours.closesAt().equals("17:30"));
    }

    @Test
    void preservesLegacyIntervalsAndAnExplicitlyClosedCalendar() {
        var saturday = List.of(new WeeklyHoursView(6, "08:00", "11:00"));
        assertThat(BookingCalendar.effectiveHours(saturday, false, policy)).isEqualTo(saturday);
        assertThat(BookingCalendar.effectiveHours(List.of(), true, policy)).isEmpty();
    }
}
