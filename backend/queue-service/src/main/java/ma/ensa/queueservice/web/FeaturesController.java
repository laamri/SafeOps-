package ma.ensa.queueservice.web;

import jakarta.validation.Valid;
import ma.ensa.queueservice.domain.QueueFeatures;
import ma.ensa.queueservice.web.Views.CounterView;
import ma.ensa.queueservice.web.Views.FullStats;
import ma.ensa.queueservice.web.Views.SimpleStats;
import ma.ensa.queueservice.web.Views.TransferRequest;
import ma.ensa.tiko.context.Module;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

/** Plan modules of queue-service (see QueueFeatures). Each endpoint declares its module. */
@RestController
@RequestMapping("/api")
public class FeaturesController {

    private final QueueFeatures features;

    public FeaturesController(QueueFeatures features) {
        this.features = features;
    }

    @Module(Module.TICKET_TRANSFER)
    @PostMapping("/tickets/{id}/transfer")
    public CounterView transfer(@PathVariable UUID id, @Valid @RequestBody TransferRequest request) {
        return features.transfer(id, request.toQueueId());
    }

    @Module(Module.EXPORT)
    @GetMapping(value = "/tickets/export", produces = "text/csv")
    public ResponseEntity<String> export(@RequestParam(required = false) String siteId,
                                         @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                         @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=tickets.csv")
                .contentType(MediaType.parseMediaType("text/csv;charset=UTF-8")).body(features.exportCsv(siteId, from, to));
    }

    /** Every plan: an organization can always take all its data (before a cancellation). */
    @Module(Module.NONE)
    @GetMapping("/export/full")
    public Map<String, Object> exportFull() {
        return features.exportFull();
    }

    @Module(Module.NONE)
    @GetMapping("/stats")
    public SimpleStats simple(@RequestParam(required = false) String siteId) {
        return features.simple(siteId);
    }

    @Module(Module.FULL_STATS)
    @GetMapping("/stats/full")
    public FullStats full(@RequestParam(required = false) String siteId,
                          @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                          @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return features.full(siteId, from, to);
    }
}
