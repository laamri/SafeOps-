package ma.ensa.platformservice.organization;

import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.UUID;

@Component
class TenantEdge {
    private static final String PATH = "/internal/domains/readiness";
    private final RestClient client;
    private final ContextSigner signer;

    TenantEdge(ContextSigner signer, @Value("${tiko.tenant.edge-url:}") String origin) {
        this.signer = signer;
        if (origin.isBlank()) {
            client = null;
            return;
        }
        var uri = URI.create(origin);
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null
                || !java.util.Set.of("", "/").contains(uri.getPath())) {
            throw new IllegalArgumentException("Tenant edge must be a configured HTTPS origin");
        }
        var requestFactory = new org.springframework.http.client.JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER).build());
        requestFactory.setReadTimeout(Duration.ofSeconds(4));
        client = RestClient.builder().baseUrl(origin).requestFactory(requestFactory).build();
    }

    private record Probe(UUID tenantId, String host, String challenge) {}
    private record Readiness(UUID tenantId, String host, String challenge, boolean routingReady,
                             boolean tlsValid, boolean oidcReady) {}

    boolean confirm(UUID tenant, String host, String challenge) {
        if (client == null) return false;
        var headers = signer.sign(TenantContext.service("organization-service"), "POST", PATH);
        try {
            var response = client.post().uri(PATH).headers(target -> headers.forEach(target::set))
                    .body(new Probe(tenant, host, challenge)).retrieve().body(Readiness.class);
            return response != null && tenant.equals(response.tenantId()) && host.equals(response.host())
                    && challenge.equals(response.challenge()) && response.routingReady() && response.tlsValid() && response.oidcReady();
        } catch (RestClientException unavailable) {
            return false;
        }
    }
}
