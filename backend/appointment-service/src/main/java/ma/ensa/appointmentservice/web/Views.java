package ma.ensa.appointmentservice.web;

import ma.ensa.appointmentservice.domain.AppointmentStatus;

import java.time.Instant;
import java.util.UUID;

public final class Views {

    private Views() {
    }

    public record AppointmentView(UUID id, String siteId, Long queueId, Instant startsAt, String reason,
                                  AppointmentStatus status, Instant createdAt, String customerName) {
    }

    public record BookRequest(
            @jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max = 128) String siteId,
            @jakarta.validation.constraints.NotNull Long queueId,
            @jakarta.validation.constraints.NotNull @jakarta.validation.constraints.Future Instant startsAt,
            @jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max = 500) String reason,
            @jakarta.validation.constraints.Size(max = 120) String customerName,
            @jakarta.validation.constraints.Email @jakarta.validation.constraints.Size(max = 254) String customerEmail) {
    }
}
