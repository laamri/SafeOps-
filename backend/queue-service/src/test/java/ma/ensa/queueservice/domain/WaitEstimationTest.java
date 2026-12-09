package ma.ensa.queueservice.domain;

import ma.ensa.tiko.context.WaitEstimation;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WaitEstimationTest {

    private final Instant now = Instant.parse("2026-12-08T09:00:00Z");

    @Test
    void freeCounterHasNoWaitForTheFirstTicket() {
        assertEquals(0L, WaitEstimation.minutes(0, 5, null, now));
    }

    @Test
    void addsRemainingCounterTimeAndTicketsAhead() {
        assertEquals(13L, WaitEstimation.minutes(2, 5, now.minusSeconds(120), now));
    }

    @Test
    void anOverdueServiceDoesNotReduceTheWaitForOtherTickets() {
        assertEquals(5L, WaitEstimation.minutes(1, 5, now.minusSeconds(600), now));
    }
}
