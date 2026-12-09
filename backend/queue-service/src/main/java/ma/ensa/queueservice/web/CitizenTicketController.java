package ma.ensa.queueservice.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import ma.ensa.queueservice.domain.PublicQueueService;
import ma.ensa.tiko.context.Module;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.UUID;

@RestController
class CitizenTicketController {
    private final PublicQueueService tickets;

    CitizenTicketController(PublicQueueService tickets) { this.tickets=tickets; }

    record Arrival(@Size(max=80) String name,@Size(max=100) String proof,@NotNull UUID requestId) {}

    @Module(Module.NONE)
    @GetMapping("/api/citizen/tickets")
    List<PublicQueueService.OwnedTicket> list() { return tickets.citizenTickets(); }

    @Module(Module.NONE)
    @PostMapping("/api/citizen/tickets/{code}")
    Views.PublicTicketView take(@PathVariable String code,@Valid @RequestBody Arrival arrival) {
        return tickets.citizenArrival(code,arrival.name(),arrival.proof(),arrival.requestId());
    }
}
