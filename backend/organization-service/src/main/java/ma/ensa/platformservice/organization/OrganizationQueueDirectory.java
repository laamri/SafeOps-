package ma.ensa.platformservice.organization;

import ma.ensa.platformservice.web.ApiException;
import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.util.UUID;

@Component
class OrganizationQueueDirectory {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(OrganizationQueueDirectory.class);
    private final ContextSigner signer;
    private final RestClient queue;
    record Reference(Long id, String organizationId) {}
    record ProvisionedQueue(Long id, String publicCode) {}
    private record ProvisionQueue(UUID organizationId, UUID siteId, UUID serviceId, String name, String prefix, int duration) {}

    OrganizationQueueDirectory(ContextSigner signer, @Value("${platform.services.queue-url:http://localhost:8081}") String url) {
        this.signer = signer;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(500));
        factory.setReadTimeout(Duration.ofSeconds(5));
        queue = RestClient.builder().baseUrl(url).requestFactory(factory).build();
    }

    long resolve(UUID organization, String code) {
        String path = "/internal/queue-reference";
        var signature = signer.sign(TenantContext.service("organization-service"), "GET", path);
        try {
            Reference ref = queue.get().uri(builder -> builder.path(path).queryParam("code", "{code}").build(code))
                    .headers(headers -> signature.forEach(headers::set)).retrieve().body(Reference.class);
            if (ref == null || ref.id() == null || !organization.toString().equals(ref.organizationId())) throw notFound();
            return ref.id();
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) throw notFound();
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "UNAVAILABLE");
        } catch (RestClientException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "UNAVAILABLE");
        }
    }

    ProvisionedQueue provision(UUID organization, UUID site, OrganizationResources.ServiceView service) {
        String path = "/internal/service-queues";
        var headers = signer.sign(TenantContext.service("organization-service"), "POST", path);
        try {
            var result = queue.post().uri(path).headers(target -> headers.forEach(target::set))
                    .body(new ProvisionQueue(organization, site, service.id(), service.name(), service.prefix(), service.durationMinutes()))
                    .retrieve().body(ProvisionedQueue.class);
            if (result == null || result.id() == null || result.publicCode() == null) throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "UNAVAILABLE");
            return result;
        } catch (RestClientResponseException e) {
            log.warn("queue-service refused the queue of service {}: HTTP {} {}", service.id(), e.getStatusCode().value(), e.getResponseBodyAsString());
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "UNAVAILABLE");
        } catch (RestClientException e) {
            log.warn("queue-service unreachable while opening the queue of service {}: {}", service.id(), e.toString());
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "UNAVAILABLE");
        }
    }

    private static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND");
    }
}
