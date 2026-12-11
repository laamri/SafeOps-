package ma.ensa.ticket;

import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.Map;

@Component
class TicketQueueClient {
    private final ContextSigner signer;
    private final RestClient queue;

    @Autowired
    TicketQueueClient(ContextSigner signer, @Value("${tiko.queue.url}") String queueUrl) {
        this(signer, client(queueUrl));
    }

    TicketQueueClient(ContextSigner signer, RestClient queue) {
        this.signer = signer;
        this.queue = queue;
    }

    private static RestClient client(String queueUrl) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(500));
        factory.setReadTimeout(Duration.ofSeconds(2));
        return RestClient.builder().baseUrl(queueUrl).requestFactory(factory).build();
    }

    ResponseEntity<?> call(HttpMethod method, String path, Object input) {
        var headers = signer.sign(TenantContext.service("ticket-service"), method.name(), path);
        try {
            var request = queue.method(method).uri(path).headers(target -> headers.forEach(target::set));
            if (input != null) request.body(input);
            return request.exchange((sent, response) -> {
                int status = response.getStatusCode().value();
                if (status != 200 && status != 201 && status != 400 && status != 404 && status != 409) {
                    return unavailable();
                }
                JsonNode body = response.bodyTo(JsonNode.class);
                if (body == null) return unavailable();
                return ResponseEntity.status(status).body(body);
            });
        } catch (RestClientException e) {
            return unavailable();
        }
    }

    private static ResponseEntity<Map<String, Object>> unavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("code", "UNAVAILABLE", "status", 503));
    }
}
