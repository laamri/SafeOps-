package ma.ensa.ticket;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import ma.ensa.tiko.context.Module;
import ma.ensa.tiko.context.TenantContextHolder;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

@RestController
class TicketController {
    record WalkIn(@Size(max = 80) String name, @Email @Size(max = 254) String email, @Size(max = 100) String proof, UUID requestId) {}
    record Arrival(@NotNull UUID appointmentId, @NotNull @Positive Long queueId,
                   @NotBlank @Size(max = 64) String organizationId, @NotBlank @Size(max = 128) String siteId,
                   @Size(max = 120) String name, @Email @Size(max = 254) String email,
                   @Size(max = 100) String proof, @Size(max = 255) String operatorSubject,
                   @Size(max = 255) String ownerSubject) {}

    private final TicketQueueClient queue;

    TicketController(TicketQueueClient queue) {
        this.queue = queue;
    }

    @Module(Module.NONE)
    @PostMapping("/api/public/queues/{code}/tickets")
    ResponseEntity<?> take(@PathVariable String code, @Valid @RequestBody(required = false) WalkIn input) {
        if (!code.matches("[A-Za-z0-9_-]{1,32}")) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "NOT_FOUND");
        }
        return queue.call(HttpMethod.POST, "/internal/tickets/queues/" + code, input);
    }

    @Module(Module.NONE)
    @GetMapping("/api/public/tickets/{id}")
    ResponseEntity<?> ticket(@PathVariable UUID id) {
        return queue.call(HttpMethod.GET, "/internal/tickets/" + id, null);
    }

    @Module(Module.NONE)
    @PostMapping("/api/public/tickets/{id}/cancel")
    ResponseEntity<?> cancel(@PathVariable UUID id) {
        return queue.call(HttpMethod.POST, "/internal/tickets/" + id + "/cancel", null);
    }

    @Module(Module.NONE)
    @PostMapping("/api/public/tickets/{id}/departure")
    ResponseEntity<?> departure(@PathVariable UUID id) {
        return queue.call(HttpMethod.POST, "/internal/tickets/" + id + "/departure", null);
    }

    @Module(Module.NONE)
    @PostMapping("/internal/appointment-arrivals")
    ResponseEntity<?> arrive(@Valid @RequestBody Arrival request) {
        if (!"appointment-service".equals(TenantContextHolder.require().subject())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "FORBIDDEN");
        }
        return queue.call(HttpMethod.POST, "/internal/appointment-arrivals", request);
    }
}
