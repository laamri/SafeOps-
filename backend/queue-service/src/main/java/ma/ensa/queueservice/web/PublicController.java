package ma.ensa.queueservice.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import ma.ensa.queueservice.domain.PublicQueueService;
import ma.ensa.queueservice.web.Views.PublicQueueView;
import ma.ensa.queueservice.web.Views.PublicTicketView;
import ma.ensa.queueservice.web.Views.TakeTicketRequest;
import ma.ensa.tiko.context.ContextHeaders;
import ma.ensa.tiko.context.Module;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Customers, no account (tiko.context.public-paths=/api/public/**): the random code of the QR code,
 * and the random tracking token the customer was given with the ticket. Neither carries an
 * organization or a site id.
 */
@RestController
@RequestMapping("/api/public")
public class PublicController {

    /** The random id the customer's browser keeps, to cap the active tickets of one device. */
    public static final String DEVICE = "X-Tiko-Device";

    private final PublicQueueService service;

    public PublicController(PublicQueueService service) {
        this.service = service;
    }

    @Module(Module.NONE)
    @GetMapping("/queues/{code}")
    public PublicQueueView queue(@PathVariable String code, HttpServletRequest request) {
        return service.queue(code, ContextHeaders.clientIp(request));
    }

    @Module(Module.NONE)
    @PostMapping("/queues/{code}/tickets")
    @ResponseStatus(HttpStatus.CREATED)
    public PublicTicketView take(@PathVariable String code, @Valid @RequestBody(required = false) TakeTicketRequest body,
                                 @RequestHeader(name = DEVICE, required = false) String device, HttpServletRequest request) {
        return service.take(code, body == null ? null : body.name(), body == null ? null : body.email(), device, ContextHeaders.clientIp(request));
    }

    @Module(Module.NONE)
    @GetMapping("/tickets/{token}")
    public PublicTicketView ticket(@PathVariable String token, HttpServletRequest request) {
        return service.ticket(token, ContextHeaders.clientIp(request));
    }

    @Module(Module.NONE)
    @PostMapping("/tickets/{token}/cancel")
    public PublicTicketView cancel(@PathVariable String token, HttpServletRequest request) {
        return service.cancel(token, ContextHeaders.clientIp(request));
    }
}
