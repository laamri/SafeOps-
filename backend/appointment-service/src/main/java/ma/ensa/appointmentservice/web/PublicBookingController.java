package ma.ensa.appointmentservice.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Future;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import ma.ensa.appointmentservice.domain.AppointmentStatus;
import ma.ensa.appointmentservice.domain.PublicBookingService;
import ma.ensa.tiko.context.Module;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/public/appointments")
public class PublicBookingController {
    public record Slots(String queueName, List<Instant> available, String color) {}
    public record PublicAppointment(UUID id, Instant startsAt, AppointmentStatus status, UUID ticketId, String serviceName) {}
    public record Booking(UUID token, PublicAppointment appointment) {}
    public record BookingRequest(@NotNull @Future Instant startsAt, @Size(max = 500) String reason,
                                 @NotBlank @Size(max = 120) String name, @NotBlank @Email @Size(max = 254) String email) {}

    public record CheckInRequest(@NotBlank @Size(max = 100) String proof) {}

    private final PublicBookingService bookings;

    public PublicBookingController(PublicBookingService bookings) {
        this.bookings = bookings;
    }

    @Module(Module.NONE)
    @GetMapping("/queues/{code}/slots")
    public Slots slots(@PathVariable String code, @RequestParam LocalDate day) {
        return bookings.slots(code, day);
    }


    @Module(Module.NONE)
    @GetMapping("/{token}")
    public PublicAppointment find(@PathVariable String token) {
        return bookings.find(token);
    }

    @Module(Module.NONE)
    @PostMapping("/{token}/check-in")
    public PublicAppointment checkIn(@PathVariable String token, @Valid @RequestBody CheckInRequest request) {
        return bookings.checkIn(token, request.proof());
    }

    @Module(Module.NONE)
    @PostMapping("/{token}/cancel")
    public PublicAppointment cancel(@PathVariable String token) {
        return bookings.cancel(token);
    }
}
