package ma.ensa.queueservice.web;

import ma.ensa.tiko.context.Module;

import jakarta.validation.Valid;
import ma.ensa.queueservice.domain.QueueService;
import ma.ensa.queueservice.web.Views.CounterView;
import ma.ensa.queueservice.web.Views.QueueCreateRequest;
import ma.ensa.queueservice.web.Views.QueueRequest;
import ma.ensa.queueservice.web.Views.QueueStatusRequest;
import ma.ensa.queueservice.web.Views.QueueView;
import ma.ensa.queueservice.web.Views.ScheduleRequest;
import ma.ensa.queueservice.web.Views.WeeklyHoursView;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Staff endpoints, reached through the api-gateway only (signed caller context, see tiko-context).
 * Public customer endpoints (QR code, ticket link) come with step 2B.
 */
@RestController
@RequestMapping("/api")
public class QueueController {

    private final QueueService service;

    public QueueController(QueueService service) {
        this.service = service;
    }

    @Module(Module.NONE)
    @GetMapping("/queues")
    public List<QueueView> queues(@RequestParam String siteId) {
        return service.queues(siteId);
    }

    @Module(Module.NONE)
    @PostMapping("/queues")
    @ResponseStatus(HttpStatus.CREATED)
    public QueueView createQueue(@Valid @RequestBody QueueCreateRequest request) {
        return service.createQueue(request);
    }

    @Module(Module.NONE)
    @PutMapping("/queues/{id}")
    public QueueView updateQueue(@PathVariable Long id, @Valid @RequestBody QueueRequest request) {
        return service.updateQueue(id, request);
    }

    @Module(Module.NONE)
    @DeleteMapping("/queues/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteQueue(@PathVariable Long id) {
        service.deleteQueue(id);
    }

    @Module(Module.NONE)
    @GetMapping("/queues/occupied-counters")
    public List<ma.ensa.queueservice.web.Views.OccupiedCounter> occupiedCounters() {
        return service.occupiedCounters();
    }

    @Module(Module.NONE)
    @GetMapping("/queues/{id}/counter")
    public CounterView counter(@PathVariable Long id, @RequestParam(required = false) UUID counterId) {
        return service.counter(id, counterId);
    }

    @Module(Module.NONE)
    @GetMapping("/queues/{id}/check-in-code")
    public java.util.Map<String, String> checkInCode(@PathVariable Long id) {
        return java.util.Map.of("proof", service.checkInCode(id));
    }

    @Module(Module.NONE)
    @PostMapping("/queues/{id}/call-next")
    public CounterView callNext(@PathVariable Long id, @RequestParam(required = false) UUID counterId) {
        return service.callNext(id, counterId);
    }

    @Module(Module.NONE)
    @PutMapping("/queues/{id}/status")
    public CounterView setStatus(@PathVariable Long id, @Valid @RequestBody QueueStatusRequest request) {
        return service.setOpen(id, request.open());
    }

    @Module(Module.NONE)
    @PostMapping("/tickets/{id}/start")
    public CounterView startService(@PathVariable UUID id) {
        return service.startService(id);
    }

    @Module(Module.NONE)
    @PostMapping("/tickets/{id}/served")
    public CounterView served(@PathVariable UUID id) {
        return service.serve(id);
    }

    @Module(Module.NONE)
    @PostMapping("/tickets/{id}/no-show")
    public CounterView noShow(@PathVariable UUID id) {
        return service.noShow(id);
    }

    @Module(Module.NONE)
    @GetMapping("/site-hours/{siteId}")
    public List<WeeklyHoursView> schedule(@PathVariable String siteId) {
        return service.schedule(siteId);
    }

    @Module(Module.NONE)
    @PutMapping("/site-hours/{siteId}")
    public List<WeeklyHoursView> replaceSchedule(@PathVariable String siteId, @Valid @RequestBody ScheduleRequest request) {
        return service.replaceSchedule(siteId, request);
    }
}
