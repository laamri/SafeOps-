package ma.ensa.queueservice.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import ma.ensa.queueservice.domain.PublicQueueService;
import ma.ensa.tiko.context.Module;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@RestController
class AssistedArrivalController {
    private final PublicQueueService queues;

    AssistedArrivalController(PublicQueueService queues) { this.queues = queues; }

    record Admission(@NotBlank @Size(max = 32) String queueCode, @Size(max = 80) String name, @NotNull UUID requestId) {}

    @Module(Module.NONE)
    @PostMapping("/api/queues/assisted-arrivals")
    Views.PublicTicketView admit(@Valid @RequestBody Admission admission) {
        return queues.assisted(admission.queueCode(), admission.name(), admission.requestId());
    }
}
