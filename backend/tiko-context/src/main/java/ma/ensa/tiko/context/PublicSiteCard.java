package ma.ensa.tiko.context;

/**
 * What a customer may see of a site (no account): its name, where it is, its colors and opening
 * hours, and the organization's type (for the words the screens use). Nothing about the
 * organization's status, plan or billing. Asked from platform-service.
 */
public record PublicSiteCard(String organizationType, String siteName, String city, String address, String shortName,
                             String color, String tint, String opensAt, String closesAt) {

    /** Where to ask. Implemented over HTTP by {@link HttpPublicSiteCards}. */
    public interface Source {
        /** @throws OrganizationStanding.StandingUnavailableException when the platform cannot answer */
        PublicSiteCard card(String organizationId, String siteId);
    }
}
