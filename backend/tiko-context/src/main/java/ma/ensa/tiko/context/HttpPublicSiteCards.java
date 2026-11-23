package ma.ensa.tiko.context;

import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.Map;

/** GET {platform}/internal/organizations/{id}/sites/{siteId}/card, signed as a SERVICE caller. */
public class HttpPublicSiteCards implements PublicSiteCard.Source {

    private final ContextSigner signer;
    private final String platformUrl;
    private final String serviceName;
    private volatile RestClient http;

    public HttpPublicSiteCards(ContextSigner signer, String platformUrl, String serviceName) {
        this.signer = signer;
        this.platformUrl = platformUrl.endsWith("/") ? platformUrl.substring(0, platformUrl.length() - 1) : platformUrl;
        this.serviceName = serviceName;
    }

    @Override
    public PublicSiteCard card(String organizationId, String siteId) {
        if (http == null) {
            http = RestClient.builder().build();
        }
        String path = "/internal/organizations/" + organizationId + "/sites/" + siteId + "/card";
        Map<String, String> headers = signer.sign(TenantContext.service(serviceName), "GET", path);
        try {
            PublicSiteCard card = http.get().uri(platformUrl + path).headers(h -> headers.forEach(h::set)).retrieve().body(PublicSiteCard.class);
            if (card == null) {
                throw new OrganizationStanding.StandingUnavailableException("no site card for " + siteId);
            }
            return card;
        } catch (RestClientException e) {
            throw new OrganizationStanding.StandingUnavailableException("platform-service did not answer the site card of " + siteId);
        }
    }
}
