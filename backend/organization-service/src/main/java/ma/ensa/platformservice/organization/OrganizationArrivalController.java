package ma.ensa.platformservice.organization;

import ma.ensa.platformservice.web.ApiException;
import ma.ensa.tiko.context.Module;
import ma.ensa.tiko.context.OrganizationArrivalProof;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextHolder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

@RestController
public class OrganizationArrivalController {
    /** address: the organization's own address, which the QR code opens (null without a tenant domain). */
    public record ArrivalCode(String proof, int lifetimeSeconds, String tenantSlug, String address) {}

    private final OrganizationArrivalProof proofs;
    private final int lifetime;
    private final TenantDomains domains;

    public OrganizationArrivalController(@Value("${tiko.context.key}") String key,
            @Value("${tiko.arrival.lifetime-seconds:90}") int lifetime, TenantDomains domains) {
        this.proofs = new OrganizationArrivalProof(key);
        this.lifetime = lifetime;
        this.domains = domains;
    }

    @Module(Module.NONE)
    @GetMapping("/api/platform/workspace/arrival-code")
    public ArrivalCode get() {
        var caller = TenantContextHolder.require().requireRole(TenantContext.ORG_ADMIN);
        if (TenantContext.SUPPORT.equals(caller.role()) || caller.readOnly() || !caller.organizationUsable()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN");
        }
        UUID org = UUID.fromString(caller.organizationId());
        return new ArrivalCode(proofs.issue(org, Instant.now(), lifetime), lifetime, "org-" + org, domains.addressOf(org));
    }
}
