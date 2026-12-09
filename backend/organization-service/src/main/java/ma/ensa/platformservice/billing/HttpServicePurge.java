package ma.ensa.platformservice.billing;

import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

import java.util.Map;
import java.util.UUID;

/**
 * The purge of a cancelled organization in the other services: POST
 * {service}/internal/organizations/{id}/purge, signed as the platform-service SERVICE caller.
 * A failure fails the purge (it is retried by the next daily job run).
 */
public class HttpServicePurge implements Purge.ServicePurge {

    private final ContextSigner signer;
    private final String baseUrl;
    private volatile RestClient http;

    public HttpServicePurge(ContextSigner signer, String baseUrl) {
        this.signer = signer;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    @Override
    public void purge(UUID organizationId) {
        if (http == null) {
            http = RestClient.builder().build();
        }
        String path = "/internal/organizations/" + organizationId + "/purge";
        Map<String, String> headers = signer.sign(TenantContext.service("platform-service"), "POST", path);
        http.post().uri(baseUrl + path).headers(h -> headers.forEach(h::set)).retrieve().toBodilessEntity();
    }

    /** One per service whose URL is configured (none in the tests). */
    @Configuration
    static class Services {

        @Bean
        @ConditionalOnProperty(name = "platform.services.queue-url")
        Purge.ServicePurge queuePurge(ContextSigner signer, @Value("${platform.services.queue-url}") String url) {
            return new HttpServicePurge(signer, url);
        }

        @Bean
        @ConditionalOnProperty(name = "platform.services.appointment-url")
        Purge.ServicePurge appointmentPurge(ContextSigner signer, @Value("${platform.services.appointment-url}") String url) {
            return new HttpServicePurge(signer, url);
        }
    }
}
