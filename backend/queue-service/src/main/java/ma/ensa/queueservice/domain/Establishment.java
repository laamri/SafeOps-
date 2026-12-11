package ma.ensa.queueservice.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;

/**
 * This service's anchor for a site. The site itself (name, address, hours shown to people) is
 * owned by platform-service; the anchor only ties queues, tickets and hours to their site and
 * organization. The id IS the platform site id. Created on first use (see QueueService).
 * <p>
 * Older columns of this table (name, city, ...) are no longer read; they stay for legacy rows.
 */
@Entity
public class Establishment {

    @Id
    private String id;

    @Column(name = "organization_id", length = 64, nullable = false)
    private String organizationId;

    @Column(name = "site_id", length = 64, nullable = false)
    private String siteId;

    @Column(nullable = false)
    private boolean active = true;

    private boolean bookingScheduleConfigured;

    protected Establishment() {
    }

    public Establishment(String organizationId, String siteId) {
        this.id = siteId;
        this.siteId = siteId;
        this.organizationId = organizationId;
    }

    public String getId() { return id; }
    public String getOrganizationId() { return organizationId; }
    public String getSiteId() { return siteId; }
    boolean hasBookingSchedule() { return bookingScheduleConfigured; }
    void markBookingScheduleConfigured() { bookingScheduleConfigured = true; }
    public boolean isActive() { return active; }
}
