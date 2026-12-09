package ma.ensa.queueservice.web;

import ma.ensa.queueservice.domain.PublicQueueService;
import ma.ensa.tiko.context.Module;
import ma.ensa.tiko.context.TenantContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.UUID;

@RestController
public class InternalStreamScopeController {
    private final PublicQueueService queues;

    public InternalStreamScopeController(PublicQueueService queues) { this.queues = queues; }

    @Module(Module.NONE)
    @GetMapping("/internal/ticket-stream/{id}")
    public PublicQueueService.StreamScope ticket(@PathVariable UUID id) {
        if (!"notification-service".equals(TenantContextHolder.require().subject())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "FORBIDDEN");
        }
        return queues.streamScope(id);
    }
}
