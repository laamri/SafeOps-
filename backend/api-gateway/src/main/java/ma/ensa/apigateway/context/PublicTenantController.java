package ma.ensa.apigateway.context;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
class PublicTenantController {
    private final CallerContextResolver contexts;

    PublicTenantController(CallerContextResolver contexts) { this.contexts = contexts; }

    record PublicTenant(String tenantId, String slug) {}

    @GetMapping("/api/public/tenant")
    PublicTenant resolve(HttpServletRequest request) {
        String id = contexts.tenantForHost(request.getServerName());
        if (id == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return new PublicTenant(id, "org-" + id);
    }
}
