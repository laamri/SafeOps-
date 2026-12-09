package ma.ensa.appointmentservice.web;

import ma.ensa.appointmentservice.domain.PublicBookingService;
import ma.ensa.tiko.context.Module;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@RestController
class AssistedAppointmentController {
    private final PublicBookingService bookings;

    AssistedAppointmentController(PublicBookingService bookings) { this.bookings = bookings; }

    @Module(Module.NONE)
    @PostMapping("/api/appointments/{id}/assisted-arrival")
    PublicBookingController.PublicAppointment checkIn(@PathVariable UUID id) {
        return bookings.checkInAssisted(id);
    }
}
