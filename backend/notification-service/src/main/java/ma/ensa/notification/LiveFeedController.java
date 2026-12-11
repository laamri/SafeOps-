package ma.ensa.notification;

import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.Module;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextHolder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Duration;
import java.util.UUID;

@RestController
class LiveFeedController {
    private final LiveFeed feed;
    private final ContextSigner signer;
    private final RestClient queue;

    LiveFeedController(LiveFeed feed, ContextSigner signer,
                       @Value("${notification.queue-url:http://localhost:8081}") String queueUrl) {
        this.feed = feed;
        this.signer = signer;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(1));
        factory.setReadTimeout(Duration.ofSeconds(2));
        queue = RestClient.builder().baseUrl(queueUrl).requestFactory(factory).build();
    }

    @Module(Module.NONE)
    @GetMapping(value = "/api/live/organization", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    ResponseEntity<SseEmitter> organization(@RequestHeader(value = "Last-Event-ID", required = false) String cursor) {
        var caller = TenantContextHolder.require().requireRole(TenantContext.ORG_ADMIN, TenantContext.MANAGER, TenantContext.AGENT);
        if (!caller.organizationUsable() || TenantContext.SUPPORT.equals(caller.role())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return stream(new LiveFeed.Scope(caller.organizationId(), null, null), cursor);
    }

    private record TicketScope(String organizationId, Long queueId) {}

    @Module(Module.NONE)
    @GetMapping(value = "/api/public/live/tickets/{id}", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    ResponseEntity<SseEmitter> ticket(@PathVariable UUID id, @RequestHeader(value = "Last-Event-ID", required = false) String cursor) {
        String path = "/internal/ticket-stream/" + id;
        var headers = signer.sign(TenantContext.service("notification-service"), "GET", path);
        TicketScope scope;
        try {
            scope = queue.get().uri(path).headers(target -> headers.forEach(target::set)).retrieve().body(TicketScope.class);
        } catch (RestClientResponseException failure) {
            if (failure.getStatusCode().value() == 404) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        } catch (RestClientException failure) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }
        if (scope == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return stream(new LiveFeed.Scope(scope.organizationId(), scope.queueId(), id), cursor);
    }

    private ResponseEntity<SseEmitter> stream(LiveFeed.Scope scope, String cursor) {
        return ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM).cacheControl(CacheControl.noStore())
                .header("X-Accel-Buffering", "no").body(feed.open(scope, cursor));
    }
}
