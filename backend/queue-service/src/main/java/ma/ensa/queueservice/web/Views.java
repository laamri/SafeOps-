package ma.ensa.queueservice.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import ma.ensa.queueservice.domain.TicketStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** What the API sends and accepts. */
public final class Views {

    private Views() {
    }

    public record QueueView(Long id, String siteId, String name, String prefix, String counter, int avgServiceMinutes,
                            long waiting, long estimatedWaitMinutes, boolean open, String publicCode) {
    }

    /**
     * What a customer sees of a queue (QR code page). "available" is false whenever the queue
     * cannot take tickets for a reason the customer does not need to know (never billing).
     */
    /**
     * A queue reached by its QR code. state: OPEN, CLOSED or UNAVAILABLE. UNAVAILABLE is one neutral
     * answer (suspended, cancelled, unpaid, read-only site or a platform that does not answer):
     * then nothing else is given, not even the queue's name.
     */
    public record PublicQueueView(String code, String state, String queueName, Long waiting, Long estimatedWaitMinutes,
                                  String organizationType, String siteName, String city, String address, String shortName,
                                  String color, String tint, String opensAt, String closesAt) {

        public static PublicQueueView unavailable(String code) {
            return new PublicQueueView(code, "UNAVAILABLE", null, null, null, null, null, null, null, null, null, null, null, null);
        }
    }

    /**
     * What a customer sees of their ticket (by its tracking token). readOnly: it can be followed,
     * not cancelled. token: given once, when the ticket is taken; null afterwards.
     */
    public record PublicTicketView(String token, String code, TicketStatus status, String queueName, String queueCode, String counter,
                                   long position, long estimatedWaitMinutes, Instant createdAt, Instant calledAt, boolean readOnly,
                                   String organizationType, String siteName, String shortName, String color, String tint) {
    }

    /** email: optional, for "bientôt votre tour" (sent only when the organization's plan has REMINDERS). */
    public record TakeTicketRequest(@Size(max = 80) String name, @jakarta.validation.constraints.Email @Size(max = 254) String email) {
    }

    public record TransferRequest(@NotNull Long toQueueId) {
    }

    /** Simple statistics (every plan): today, Africa/Casablanca. */
    public record SimpleStats(String day, long waiting, long servedToday, long noShowToday, long cancelledToday, long ticketsToday) {
    }

    public record DayStats(String day, long tickets, long served, long noShow, long cancelled, Long averageWaitMinutes) {
    }

    public record QueueStats(Long queueId, String queueName, long tickets, long served, Long averageWaitMinutes) {
    }

    /** Full statistics (FULL_STATS module): per day and per queue over a period, busiest hour. */
    public record FullStats(String from, String to, List<DayStats> days, List<QueueStats> queues, Integer busiestHour) {
    }

    public record TicketView(UUID id, String code, TicketStatus status, Long queueId, String queueName, String counter,
                             String customerName, long position, long estimatedWaitMinutes, Instant createdAt, Instant calledAt) {
    }

    public record CounterView(QueueView queue, TicketView current, List<TicketView> waiting) {
    }

    public record QueueRequest(
            @NotBlank @Size(max = 80) String name,
            @NotBlank @Pattern(regexp = "[A-Z0-9]{1,4}", message = "prefix is 1 to 4 capital letters or digits") String prefix,
            @Min(1) @Max(240) int avgServiceMinutes,
            @NotBlank @Size(max = 40) String counter) {
    }

    /** The site comes in the body; whether the caller may use it is decided by the database. */
    public record QueueCreateRequest(
            @NotBlank @Size(max = 64) String siteId,
            @NotBlank @Size(max = 80) String name,
            @NotBlank @Pattern(regexp = "[A-Z0-9]{1,4}", message = "prefix is 1 to 4 capital letters or digits") String prefix,
            @Min(1) @Max(240) int avgServiceMinutes,
            @NotBlank @Size(max = 40) String counter) {
    }

    public record QueueStatusRequest(@NotNull Boolean open) {
    }

    public record WeeklyHoursView(int dayOfWeek, String opensAt, String closesAt) {
    }

    public record WeeklyHoursRequest(
            @NotNull @Min(1) @Max(7) Integer dayOfWeek,
            @NotNull @Pattern(regexp = "([01]\\d|2[0-3]):[0-5]\\d") String opensAt,
            @NotNull @Pattern(regexp = "([01]\\d|2[0-3]):[0-5]\\d") String closesAt) {
    }

    public record ScheduleRequest(@NotNull @Size(max = 28) List<@Valid WeeklyHoursRequest> intervals) {
    }
}
