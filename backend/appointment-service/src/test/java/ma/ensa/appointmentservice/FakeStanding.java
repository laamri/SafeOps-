package ma.ensa.appointmentservice;

import ma.ensa.tiko.context.OrganizationStanding;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * platform-service's answer, in the tests: the REAL status of each organization, set by the test.
 * Unknown organizations are ACTIVE; "DOWN" makes the platform unreachable.
 */
@Component
public class FakeStanding implements OrganizationStanding.Source {

    public static final Map<String, String> STATUS = new ConcurrentHashMap<>();
    public static final Map<String, Boolean> READ_ONLY_SITES = new ConcurrentHashMap<>();
    /** The plan's modules per organization (none when not set). */
    public static final Map<String, java.util.List<String>> MODULES = new ConcurrentHashMap<>();

    public static void reset() {
        STATUS.clear();
        READ_ONLY_SITES.clear();
        MODULES.clear();
    }

    @Override
    public OrganizationStanding standing(String organizationId, String siteId) {
        String status = STATUS.getOrDefault(organizationId, "ACTIVE");
        if ("DOWN".equals(status)) {
            throw new OrganizationStanding.StandingUnavailableException("platform down (test)");
        }
        return new OrganizationStanding(status, true, READ_ONLY_SITES.getOrDefault(siteId, false), MODULES.getOrDefault(organizationId, java.util.List.of()));
    }
}
