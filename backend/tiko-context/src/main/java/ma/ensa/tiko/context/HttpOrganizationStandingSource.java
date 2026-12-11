package ma.ensa.tiko.context;

import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.URI;
import java.util.Map;

/**
 * Asks platform-service GET /internal/organizations/{id}/standing?site=..., signed as a SERVICE
 * caller (the same HMAC key as the gateway's contexts). Never cached: the answer must be the
 * status of now.
 */
public class HttpOrganizationStandingSource implements OrganizationStanding.Source {

    private final ContextSigner signer;
    private final String platformUrl;
    private final String serviceName;
    private volatile RestClient http;

    public HttpOrganizationStandingSource(ContextSigner signer, String platformUrl, String serviceName) {
        this.signer = signer;
        this.platformUrl = platformUrl.endsWith("/") ? platformUrl.substring(0, platformUrl.length() - 1) : platformUrl;
        this.serviceName = serviceName;
    }

    private RestClient http() {
        if (http == null) {
            http = RestClient.builder().build();
        }
        return http;
    }

    @Override
    public OrganizationStanding standing(String organizationId, String siteId) {
        String path = "/internal/organizations/" + organizationId + "/standing";
        URI uri = URI.create(platformUrl + path + "?site=" + java.net.URLEncoder.encode(siteId == null ? "" : siteId, java.nio.charset.StandardCharsets.UTF_8));
        Map<String, String> headers = signer.sign(TenantContext.service(serviceName), "GET", path);
        try {
            OrganizationStanding answer = http().get().uri(uri)
                    .headers(h -> headers.forEach(h::set))
                    .retrieve()
                    .body(OrganizationStanding.class);
            return answer == null ? OrganizationStanding.UNKNOWN : answer;
        } catch (RestClientException e) {
            throw new OrganizationStanding.StandingUnavailableException("platform-service did not answer the standing of " + organizationId);
        }
    }
}
