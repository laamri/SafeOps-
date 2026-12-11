package ma.ensa.apigateway.context;

import ma.ensa.apigateway.auth.AuthenticatedUser;
import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.List;

/**
 * Asks platform-service (GET /internal/context) as a SERVICE caller, signed with the shared key.
 * That path is never routed by the gateway: only backend services can reach it.
 */
@Component
public class PlatformCallerContextResolver implements CallerContextResolver {

    static final String PATH = "/internal/context";

    private final ContextSigner signer;
    private final String platformUrl;
    // created on first use: no socket is opened while the gateway starts
    private volatile RestClient client;

    public PlatformCallerContextResolver(ContextSigner signer, @Value("${platform.url:http://localhost:8085}") String platformUrl) {
        this.signer = signer;
        this.platformUrl = platformUrl;
    }

    /** What the platform answers: the chosen membership, or an empty organization. */
    record Answer(String organizationId, String organizationStatus, String role, List<String> siteIds, boolean readOnly, List<String> modules) {
    }

    @Override
    public TenantContext resolve(AuthenticatedUser user, String requestedOrganization) {
        return resolve(user, requestedOrganization, null, null);
    }

    @Override
    public TenantContext resolve(AuthenticatedUser user, String requestedOrganization, String method, String path) {
        String uri = UriComponentsBuilder.fromUriString(platformUrl + PATH)
                .queryParam("subject", user.subject())
                .queryParamIfPresent("organization", java.util.Optional.ofNullable(requestedOrganization).filter(s -> !s.isBlank()))
                .queryParamIfPresent("method", java.util.Optional.ofNullable(method))
                .queryParamIfPresent("path", java.util.Optional.ofNullable(path))
                .build().encode().toUriString();
        try {
            Answer answer = http().get().uri(uri)
                    .headers(h -> signer.sign(TenantContext.service("api-gateway"), "GET", PATH).forEach(h::set))
                    .retrieve()
                    .body(Answer.class);
            if (answer == null) {
                throw new PlatformUnavailableException("empty answer", null);
            }
            return new TenantContext(user.subject(), user.email(), answer.organizationId(), answer.organizationStatus(),
                    answer.role(), answer.siteIds(), answer.readOnly(), answer.modules());
        } catch (RestClientException e) {
            throw new PlatformUnavailableException("platform-service did not answer: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean citizenMembership(TenantContext citizen, boolean enroll) {
        String path = "/internal/citizen-membership";
        try {
            return Boolean.TRUE.equals(http().post().uri(platformUrl + path)
                .headers(h -> signer.sign(TenantContext.service("api-gateway"), "POST", path).forEach(h::set))
                .body(java.util.Map.of("organization", citizen.organizationId(), "subject", citizen.subject(),
                    "email", citizen.email(), "enroll", enroll))
                .retrieve().body(Boolean.class));
        } catch (RestClientException failure) {
            throw new PlatformUnavailableException("Citizen membership unavailable", failure);
        }
    }

    private record HostContext(String tenantId, String slug) {}

    @Override
    public String tenantForHost(String host) {
        String path = "/internal/tenant/resolve";
        try {
            var answer = http().get().uri(platformUrl + path + "?host={host}", host)
                    .headers(h -> signer.sign(TenantContext.service("api-gateway"), "GET", path).forEach(h::set))
                    .retrieve().body(HostContext.class);
            return answer == null ? null : answer.tenantId();
        } catch (org.springframework.web.client.RestClientResponseException failure) {
            if (failure.getStatusCode().value() == 404 || failure.getStatusCode().value() == 400) return null;
            throw new PlatformUnavailableException("tenant registry unavailable", failure);
        } catch (RestClientException failure) {
            throw new PlatformUnavailableException("tenant registry unavailable", failure);
        }
    }

    private RestClient http() {
        RestClient current = client;
        if (current == null) {
            synchronized (this) {
                if (client == null) {
                    client = RestClient.create();
                }
                current = client;
            }
        }
        return current;
    }
}
