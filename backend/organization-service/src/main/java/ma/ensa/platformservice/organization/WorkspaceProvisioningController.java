package ma.ensa.platformservice.organization;

import ma.ensa.tiko.context.Module;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import java.util.Map;

@RestController
class WorkspaceProvisioningController {
    private final WorkspaceOnboarding onboarding;

    WorkspaceProvisioningController(WorkspaceOnboarding onboarding) { this.onboarding = onboarding; }

    record ProvisionRequest(@jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max=64) String subject) {}

    @Module(Module.NONE)
    @PostMapping("/internal/onboarding/{organization}/workspace")
    Map<String,String> internal(@org.springframework.web.bind.annotation.PathVariable java.util.UUID organization,
            @jakarta.validation.Valid @org.springframework.web.bind.annotation.RequestBody ProvisionRequest request) {
        if (!"onboarding-service".equals(ma.ensa.tiko.context.TenantContextHolder.require().subject())) {
            throw new ma.ensa.platformservice.web.ApiException(org.springframework.http.HttpStatus.FORBIDDEN, "FORBIDDEN");
        }
        return Map.of("id", onboarding.provisionFromOnboarding(organization, request.subject()));
    }

    @Module(Module.NONE)
    @PostMapping("/api/platform/workspace/provision")
    Map<String,String> provision() { return Map.of("id",onboarding.provisionWorkspace()); }
}
