package ma.ensa.onboarding_service.service;

import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.ContextSigner;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;
import java.time.Duration;

@Service
public class OnboardingService {
    private final RestClient organizations;
    private final ContextSigner signer;

    public OnboardingService(ContextSigner signer, @Value("${onboarding.organization-url}") String url) {
        this.signer = signer;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(10));
        organizations = RestClient.builder().baseUrl(url).requestFactory(factory).build();
    }

    private record Request(String subject) {}
    private record Provisioned(String id) {}

    public String provision(TenantContext caller) {
        String path = "/internal/onboarding/" + caller.organizationId() + "/workspace";
        var headers = signer.sign(TenantContext.service("onboarding-service"), "POST", path);
        try {
            var response = organizations.post().uri(path).headers(target -> headers.forEach(target::set))
                    .body(new Request(caller.subject())).retrieve().body(Provisioned.class);
            if (response != null && response.id() != null) return response.id();
        } catch (RestClientResponseException failure) {
            if (failure.getStatusCode().value() == 403 || failure.getStatusCode().value() == 409) {
                throw new ResponseStatusException(failure.getStatusCode(),
                        failure.getStatusCode().value() == 403 ? "FORBIDDEN" : "INVALID_TRANSITION");
            }
        } catch (RestClientException ignored) {
            // Organization owns the transaction and supports retries.
        }
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "UNAVAILABLE");
    }
}
