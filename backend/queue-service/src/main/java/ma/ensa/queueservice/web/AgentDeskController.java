package ma.ensa.queueservice.web;

import ma.ensa.queueservice.domain.AgentDeskService;
import ma.ensa.tiko.context.Module;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
public class AgentDeskController {
    private final AgentDeskService desks;

    public AgentDeskController(AgentDeskService desks) {
        this.desks = desks;
    }

    @Module(Module.NONE)
    @org.springframework.web.bind.annotation.GetMapping("/api/queues/counter-presence")
    public java.util.List<Views.CounterPresence> presence() { return desks.presence(); }

    record Command(UUID counterId, Boolean paused, boolean release) {}

    @Module(Module.NONE)
    @PostMapping("/api/queues/agent-desk")
    public Views.AgentDesk synchronize(@RequestBody Command command) {
        return desks.synchronize(command.counterId(), command.paused(), command.release());
    }
}
