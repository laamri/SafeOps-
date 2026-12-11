package ma.ensa.platformservice.organization;

import ma.ensa.platformservice.web.ApiException;
import ma.ensa.tiko.context.Module;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import java.time.LocalTime;
import java.util.UUID;

@RestController
@RequestMapping("/api/platform/workspace/resource-hours")
class ResourceHoursController {
    private final JdbcClient jdbc;

    ResourceHoursController(JdbcClient jdbc) { this.jdbc = jdbc; }

    record Input(LocalTime opensAt, LocalTime closesAt) {}

    @Module(Module.NONE)
    @PutMapping("/{kind}/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void save(@PathVariable String kind, @PathVariable UUID id, @RequestBody Input input) {
        var caller = TenantContextHolder.require().requireRole(TenantContext.ORG_ADMIN);
        if (!TenantContext.ORG_ADMIN.equals(caller.role())) throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN");
        String table = switch (kind) {
            case "counters" -> "organization_counter";
            case "services" -> "organization_service_definition";
            default -> throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND");
        };
        if ((input.opensAt() == null) != (input.closesAt() == null)
                || (input.opensAt() != null && !input.opensAt().isBefore(input.closesAt()))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID");
        }
        int changed = jdbc.sql("UPDATE " + table + " SET opens_at=?, closes_at=? WHERE organization_id=? AND id=?")
                .params(input.opensAt(), input.closesAt(), UUID.fromString(caller.organizationId()), id).update();
        if (changed == 0) throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND");
    }
}
