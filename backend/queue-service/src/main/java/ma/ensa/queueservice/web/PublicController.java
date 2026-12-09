package ma.ensa.queueservice.web;

import ma.ensa.tiko.context.Module;

import jakarta.validation.Valid;
import ma.ensa.queueservice.domain.PublicQueueService;
import ma.ensa.queueservice.web.Views.PublicQueueView;
import ma.ensa.queueservice.web.Views.PublicTicketView;
import ma.ensa.queueservice.web.Views.TakeTicketRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Customers, no account (tiko.context.public-paths=/api/public/**): the queue code from the QR
 * code, the ticket id the customer was given. Neither carries an organization or site id.
 */
@RestController
@RequestMapping("/api/public")
public class PublicController {

    private final PublicQueueService service;

    public PublicController(PublicQueueService service) {
        this.service = service;
    }

    @Module(Module.NONE)
    @GetMapping("/queues/{code}")
    public PublicQueueView queue(@PathVariable String code) {
        return service.queue(code);
    }

    @Module(Module.NONE)
    @GetMapping("/organizations/{slug}/queues")
    public java.util.List<PublicQueueService.CatalogEntry> organizationQueues(@PathVariable String slug) {
        var id = ma.ensa.tiko.context.TenantSlug.parse(slug).orElseThrow(() ->
                new org.springframework.web.server.ResponseStatusException(HttpStatus.NOT_FOUND, "NOT_FOUND"));
        return service.catalog(id.toString());
    }

    @Module(Module.NONE)
    @PostMapping("/queues/{code}/tickets")
    @ResponseStatus(HttpStatus.CREATED)
    public PublicTicketView take(@PathVariable String code, @Valid @RequestBody(required = false) TakeTicketRequest request) {
        return service.take(code, request == null ? null : request.name(), request == null ? null : request.email(), request == null ? null : request.proof(), request == null ? null : request.requestId());
    }

    @Module(Module.NONE)
    @GetMapping("/tickets/{id}")
    public PublicTicketView ticket(@PathVariable UUID id) {
        return service.ticket(id);
    }

    @Module(Module.NONE)
    @PostMapping("/tickets/{id}/departure")
    public PublicTicketView confirmDeparture(@PathVariable UUID id) {
        return service.confirmDeparture(id);
    }

    @Module(Module.NONE)
    @PostMapping("/tickets/{id}/cancel")
    public PublicTicketView cancel(@PathVariable UUID id) {
        return service.cancel(id);
    }
}
