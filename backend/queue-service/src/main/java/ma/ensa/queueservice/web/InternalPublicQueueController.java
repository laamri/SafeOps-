package ma.ensa.queueservice.web;

import ma.ensa.queueservice.domain.PublicQueueService;
import ma.ensa.queueservice.domain.PublicQueueService.QueueForBooking;
import ma.ensa.tiko.context.Module;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * Backend-to-backend only (/internal/**, SERVICE callers): appointment-service resolves the public
 * code of a QR code into the queue, its site and organization, for a customer's booking.
 */
@RestController
public class InternalPublicQueueController {

    private final PublicQueueService service;

    public InternalPublicQueueController(PublicQueueService service) {
        this.service = service;
    }

    @Module(Module.NONE)
    @GetMapping("/internal/public-queues/{code}")
    public QueueForBooking forBooking(@PathVariable String code) {
        return service.forBooking(code);
    }
}
