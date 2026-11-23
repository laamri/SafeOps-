package ma.ensa.queueservice;

import ma.ensa.tiko.context.PublicSiteCard;
import org.springframework.stereotype.Component;

/** platform-service's public card of a site, in the tests: the site id is its name. */
@Component
public class FakeCards implements PublicSiteCard.Source {

    @Override
    public PublicSiteCard card(String organizationId, String siteId) {
        return new PublicSiteCard("clinic", "Site " + siteId, "Rabat", "1 rue X", "SX", "#0f766e", "#ccfbf1", "08:00", "18:00");
    }
}
