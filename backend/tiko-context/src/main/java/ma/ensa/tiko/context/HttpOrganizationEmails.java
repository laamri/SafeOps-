package ma.ensa.tiko.context;

import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Duration;

import java.util.Map;

/** POST {platform}/internal/organizations/{id}/emails, signed as a SERVICE caller. */
public class HttpOrganizationEmails implements OrganizationEmails {

    private final ContextSigner signer;
    private final String platformUrl;
    private final String serviceName;
    private volatile RestClient http;

    public HttpOrganizationEmails(ContextSigner signer, String platformUrl, String serviceName) {
        this.signer = signer;
        this.platformUrl = platformUrl.endsWith("/") ? platformUrl.substring(0, platformUrl.length() - 1) : platformUrl;
        this.serviceName = serviceName;
    }

    @Override
    public void send(String organizationId, String recipient, String subject, String body) {
        if (http == null) {
            var factory = new SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(Duration.ofSeconds(2));
            factory.setReadTimeout(Duration.ofSeconds(3));
            http = RestClient.builder().requestFactory(factory).build();
        }
        String path = "/internal/organizations/" + organizationId + "/emails";
        Map<String, String> headers = signer.sign(TenantContext.service(serviceName), "POST", path);
        http.post().uri(platformUrl + path).headers(h -> headers.forEach(h::set))
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .body(Map.of("recipient", recipient, "subject", subject, "body", body))
                .retrieve().toBodilessEntity();
    }
}
