package ma.ensa.queueservice.domain;

import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.QueueServicePolicy;
import ma.ensa.tiko.context.TenantContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;

@Component
class OrganizationQueuePolicies {
    private final ContextSigner signer;
    private final RestClient organization;

    OrganizationQueuePolicies(ContextSigner signer, @Value("${tiko.resource-policy.url:}") String url) {
        this.signer = signer;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(500));
        factory.setReadTimeout(Duration.ofSeconds(2));
        organization = url.isBlank() ? null : RestClient.builder().baseUrl(url).requestFactory(factory).build();
    }

    record AgentStation(java.util.UUID id, String code, String name, boolean active, boolean maintenance, java.util.List<Long> queueIds, java.time.LocalTime opensAt, java.time.LocalTime closesAt) {}

    java.util.List<AgentStation> stations(TenantContext caller) {
        return stationList("/internal/organizations/" + caller.organizationId() + "/agent-stations", caller.subject());
    }

    java.util.List<AgentStation> capacity(String organizationId) {
        return stationList("/internal/organizations/" + organizationId + "/booking-capacity", null);
    }

    private java.util.List<AgentStation> stationList(String path, String subject) {
        if (organization == null) return java.util.List.of();
        var signature = signer.sign(TenantContext.service("queue-service"), "GET", path);
        try {
            var result = organization.get().uri(builder -> subject == null ? builder.path(path).build()
                            : builder.path(path).queryParam("subject", "{subject}").build(subject))
                    .headers(headers -> signature.forEach(headers::set)).retrieve().body(AgentStation[].class);
            if (result != null) return java.util.List.of(result);
        } catch (RestClientException ignored) {
            // Fail closed when the authority for assignments is unavailable.
        }
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "UNAVAILABLE");
    }

    QueueServicePolicy forQueue(ServiceQueue queue) {
        if (organization == null) return QueueServicePolicy.legacy();
        String path = "/internal/organizations/" + queue.getOrganizationId() + "/queue-policies/" + queue.getId();
        var signature = signer.sign(TenantContext.service("queue-service"), "GET", path);
        try {
            var policy = organization.get().uri(path).headers(headers -> signature.forEach(headers::set))
                    .retrieve().body(QueueServicePolicy.class);
            if (policy != null) return policy;
        } catch (RestClientException ignored) {
            // An unavailable policy must not reopen a disabled admission mode.
        }
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "UNAVAILABLE");
    }
}
