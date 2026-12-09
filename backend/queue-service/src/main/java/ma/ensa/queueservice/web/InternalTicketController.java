package ma.ensa.queueservice.web;

import jakarta.validation.Valid;
import ma.ensa.queueservice.domain.PublicQueueService;
import ma.ensa.tiko.context.Module;
import ma.ensa.tiko.context.TenantContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

@RestController
@RequestMapping("/internal/tickets")
public class InternalTicketController {
    private final PublicQueueService queues;

    public InternalTicketController(PublicQueueService queues) {
        this.queues = queues;
    }

    @Module(Module.NONE)
    @PostMapping("/queues/{code}")
    @ResponseStatus(HttpStatus.CREATED)
    public Views.PublicTicketView take(@PathVariable String code, @Valid @RequestBody(required = false) Views.TakeTicketRequest input) {
        requireTicketService();
        return queues.take(code, input == null ? null : input.name(), input == null ? null : input.email(), input == null ? null : input.proof(), input == null ? null : input.requestId());
    }

    @Module(Module.NONE)
    @GetMapping("/{id}")
    public Views.PublicTicketView ticket(@PathVariable UUID id) {
        requireTicketService();
        return queues.ticket(id);
    }

    @Module(Module.NONE)
    @PostMapping("/{id}/cancel")
    public Views.PublicTicketView cancel(@PathVariable UUID id) {
        requireTicketService();
        return queues.cancel(id);
    }

    @Module(Module.NONE)
    @PostMapping("/{id}/departure")
    public Views.PublicTicketView departure(@PathVariable UUID id) {
        requireTicketService();
        return queues.confirmDeparture(id);
    }

    private static void requireTicketService() {
        if (!"ticket-service".equals(TenantContextHolder.require().subject())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "FORBIDDEN");
        }
    }
}
