package ma.ensa.platformservice.organization;

import ma.ensa.tiko.context.Module;
import ma.ensa.tiko.context.TenantContextHolder;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@RestController
class CitizenMembership {
    private final JdbcClient jdbc;
    private final ma.ensa.tiko.context.TenantDatabase tenants;
    CitizenMembership(JdbcClient jdbc, ma.ensa.tiko.context.TenantDatabase tenants) { this.jdbc = jdbc; this.tenants = tenants; }
    record Request(UUID organization, String subject, String email, boolean enroll) {}

    @Module(Module.NONE)
    @PostMapping("/internal/citizen-membership")
    @org.springframework.transaction.annotation.Transactional
    boolean resolve(@RequestBody Request input) {
        var service = TenantContextHolder.require();
        if (!service.isService() || !"api-gateway".equals(service.subject())) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN);
        }
        var scope = new ma.ensa.tiko.context.TenantContext(input.subject(), input.email(), input.organization().toString(),
            "", "CITIZEN", java.util.List.of(), false);
        return tenants.as(scope, "", () -> input.enroll() ? enroll() : registered());
    }

    private boolean registered() {
        var caller = TenantContextHolder.require().requireCitizen();
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM citizen_membership m JOIN organization o ON o.id=m.organization_id WHERE m.organization_id=? AND m.subject=? AND o.status IN ('ACTIVE','PAST_DUE'))")
            .params(UUID.fromString(caller.organizationId()), caller.subject()).query(Boolean.class).single();
    }

    private boolean enroll() {
        var caller = TenantContextHolder.require().requireCitizen();
        jdbc.sql("INSERT INTO citizen_membership(organization_id,subject,email) SELECT id,?,? FROM organization WHERE id=? AND status IN ('ACTIVE','PAST_DUE') ON CONFLICT DO NOTHING")
            .params(caller.subject(), caller.email(), UUID.fromString(caller.organizationId())).update();
        return registered();
    }
}
