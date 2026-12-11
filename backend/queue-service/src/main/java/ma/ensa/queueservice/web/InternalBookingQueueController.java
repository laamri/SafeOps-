package ma.ensa.queueservice.web;

import ma.ensa.queueservice.domain.PublicQueueService;
import ma.ensa.tiko.context.Module;
import ma.ensa.tiko.context.TenantContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class InternalBookingQueueController {

    private final PublicQueueService queues;

    private final ma.ensa.queueservice.domain.QueueService staffQueues;

    public InternalBookingQueueController(PublicQueueService queues, ma.ensa.queueservice.domain.QueueService staffQueues) {
        this.queues = queues;
        this.staffQueues = staffQueues;
    }

    @Module(Module.NONE)
    @GetMapping("/internal/booking-queue")
    public Views.BookingQueue bookingQueue(@RequestParam String code) {
        requireAppointmentService();
        return queues.bookingQueue(code);
    }

    @Module(Module.NONE)
    @GetMapping("/internal/staff-booking-queue")
    public Views.BookingQueue staffBookingQueue(@RequestParam long id, @RequestParam @Size(max = 64) String organization, @RequestParam @Size(max = 64) String site) {
        requireAppointmentService();
        return queues.staffBookingQueue(id, organization, site);
    }

    @Module(Module.NONE)
    @GetMapping("/internal/queue-reference")
    public PublicQueueService.QueueReference queueReference(@RequestParam String code) {
        if (!"organization-service".equals(TenantContextHolder.require().subject())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "FORBIDDEN");
        }
        return queues.queueReference(code);
    }

    public record ProvisionQueue(@NotNull UUID organizationId, @NotNull UUID siteId, @NotNull UUID serviceId,
                                 @NotBlank @Size(max = 120) String name, @NotBlank @Size(max = 4) String prefix,
                                 @jakarta.validation.constraints.Min(1) @jakarta.validation.constraints.Max(240) int duration) {}

    @Module(Module.NONE)
    @PostMapping("/internal/service-queues")
    public ProvisionedQueue provision(@Valid @RequestBody ProvisionQueue input) {
        if (!"organization-service".equals(TenantContextHolder.require().subject())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "FORBIDDEN");
        }
        var queue = staffQueues.provisionServiceQueue(input.organizationId(), input.siteId(), input.serviceId(), input.name(),
                input.prefix(), input.duration());
        return new ProvisionedQueue(queue.id(), queue.publicCode());
    }

    public record ProvisionedQueue(Long id, String publicCode) {}

    public record Arrival(@NotNull UUID appointmentId, @NotNull Long queueId, @NotBlank String organizationId,
                          @NotBlank String siteId, String name, String email, @Size(max = 100) String proof, @Size(max = 255) String operatorSubject,
                          @Size(max = 255) String ownerSubject) {}

    @Module(Module.NONE)
    @PostMapping("/internal/appointment-arrivals")
    public java.util.Map<String, UUID> arrive(@Valid @RequestBody Arrival request) {
        String caller = TenantContextHolder.require().subject();
        if (!"ticket-service".equals(caller) && !"appointment-service".equals(caller)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "FORBIDDEN");
        }
        return java.util.Map.of("ticketId", queues.takeForAppointment(request));
    }

    private static void requireAppointmentService() {
        if (!"appointment-service".equals(TenantContextHolder.require().subject())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "FORBIDDEN");
        }
    }
}
