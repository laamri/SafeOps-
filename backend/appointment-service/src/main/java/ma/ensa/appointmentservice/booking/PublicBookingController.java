package ma.ensa.appointmentservice.booking;

import jakarta.servlet.http.HttpServletRequest;
import ma.ensa.appointmentservice.booking.PublicBookingService.BookingRequest;
import ma.ensa.appointmentservice.booking.PublicBookingService.PublicAppointmentView;
import ma.ensa.appointmentservice.booking.PublicBookingService.SlotsView;
import ma.ensa.tiko.context.ContextHeaders;
import ma.ensa.tiko.context.Module;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.LocalDate;

/**
 * Customers, no account (tiko.context.public-paths=/api/public/**): the public code of the QR
 * code for booking, the random token of the management link afterwards. Neither carries an
 * organization or a site id.
 */
@RestController
@RequestMapping("/api/public")
public class PublicBookingController {

    public record MoveRequest(Instant startsAt) {
    }

    private final PublicBookingService booking;

    public PublicBookingController(PublicBookingService booking) {
        this.booking = booking;
    }

    @Module(Module.NONE)
    @GetMapping("/booking/{code}/slots")
    public SlotsView slots(@PathVariable String code, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                           @RequestParam(defaultValue = "14") int days, HttpServletRequest request) {
        return booking.slots(code, from, days, ContextHeaders.clientIp(request));
    }

    @Module(Module.NONE)
    @PostMapping("/booking/{code}")
    @ResponseStatus(HttpStatus.CREATED)
    public PublicAppointmentView book(@PathVariable String code, @RequestBody BookingRequest body, HttpServletRequest request) {
        return booking.book(code, body, ContextHeaders.clientIp(request));
    }

    @Module(Module.NONE)
    @GetMapping("/appointments/{token}")
    public PublicAppointmentView appointment(@PathVariable String token, HttpServletRequest request) {
        return booking.byToken(token, ContextHeaders.clientIp(request));
    }

    @Module(Module.NONE)
    @GetMapping("/appointments/{token}/slots")
    public SlotsView slotsForMove(@PathVariable String token, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                  @RequestParam(defaultValue = "14") int days, HttpServletRequest request) {
        return booking.slotsForMove(token, from, days, ContextHeaders.clientIp(request));
    }

    @Module(Module.NONE)
    @PostMapping("/appointments/{token}/cancel")
    public PublicAppointmentView cancel(@PathVariable String token, HttpServletRequest request) {
        return booking.cancel(token, ContextHeaders.clientIp(request));
    }

    @Module(Module.NONE)
    @PostMapping("/appointments/{token}/move")
    public PublicAppointmentView move(@PathVariable String token, @RequestBody MoveRequest body, HttpServletRequest request) {
        return booking.move(token, body == null ? null : body.startsAt(), ContextHeaders.clientIp(request));
    }
}
