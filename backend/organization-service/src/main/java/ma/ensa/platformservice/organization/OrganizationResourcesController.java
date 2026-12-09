package ma.ensa.platformservice.organization;

import jakarta.validation.Valid;
import ma.ensa.tiko.context.Module;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/platform/workspace")
public class OrganizationResourcesController {
    private final OrganizationResources resources;

    public OrganizationResourcesController(OrganizationResources resources) {
        this.resources = resources;
    }

    @Module(Module.NONE)
    @GetMapping("/services")
    public List<OrganizationResources.ServiceView> services() {
        return resources.services();
    }

    @Module(Module.NONE)
    @PostMapping("/services")
    @ResponseStatus(HttpStatus.CREATED)
    public OrganizationResources.ServiceView createService(@Valid @RequestBody OrganizationResources.ServiceInput input) {
        return resources.saveService(null, input);
    }

    @Module(Module.NONE)
    @PutMapping("/services/{id}")
    public OrganizationResources.ServiceView updateService(@PathVariable UUID id, @Valid @RequestBody OrganizationResources.ServiceInput input) {
        return resources.saveService(id, input);
    }

    @Module(Module.NONE)
    @PostMapping("/services/{id}/queue")
    public OrganizationResources.ServiceView ensureServiceQueue(@PathVariable UUID id) {
        return resources.ensureServiceQueue(id);
    }

    @Module(Module.NONE)
    @DeleteMapping("/services/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deactivateService(@PathVariable UUID id) {
        resources.deactivateService(id);
    }

    @Module(Module.NONE)
    @GetMapping("/counters")
    public List<OrganizationResources.CounterView> counters() {
        return resources.counters();
    }

    @Module(Module.NONE)
    @PutMapping("/counter-links")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void saveLinks(@Valid @RequestBody OrganizationResources.LinkChanges input) {
        resources.saveLinks(input);
    }

    @Module(Module.NONE)
    @GetMapping("/counter-stations")
    public List<OrganizationResources.CounterStation> counterStations() {
        return resources.counterStations();
    }

    @Module(Module.NONE)
    @PostMapping("/counters")
    @ResponseStatus(HttpStatus.CREATED)
    public OrganizationResources.CounterView createCounter(@Valid @RequestBody OrganizationResources.CounterInput input) {
        return resources.saveCounter(null, input);
    }

    @Module(Module.NONE)
    @PutMapping("/counters/{id}")
    public OrganizationResources.CounterView updateCounter(@PathVariable UUID id, @Valid @RequestBody OrganizationResources.CounterInput input) {
        return resources.saveCounter(id, input);
    }

    @Module(Module.NONE)
    @DeleteMapping("/counters/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deactivateCounter(@PathVariable UUID id) {
        resources.deactivateCounter(id);
    }

    @Module(Module.NONE)
    @GetMapping("/agents")
    public List<OrganizationResources.AgentView> agents() {
        return resources.agents();
    }

    @Module(Module.NONE)
    @PutMapping("/agents/{id}/assignments")
    public OrganizationResources.AgentView assign(@PathVariable UUID id, @Valid @RequestBody OrganizationResources.Assignments input) {
        return resources.assign(id, input);
    }
}
