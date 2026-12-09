package ma.ensa.onboarding_service.controller;

import ma.ensa.onboarding_service.service.OnboardingService;
import ma.ensa.tiko.context.Module;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import java.util.Map;

@RestController
public class OnboardingController {
    private final OnboardingService onboarding;

    public OnboardingController(OnboardingService onboarding) { this.onboarding = onboarding; }

    @Module(Module.NONE)
    @PostMapping("/api/onboarding/workspace")
    Map<String,String> provision() {
        var caller = TenantContextHolder.require();
        if (!TenantContext.ORG_ADMIN.equals(caller.role()) || !caller.hasOrganization()
                || !caller.organizationUsable() || caller.readOnly()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "FORBIDDEN");
        }
        return Map.of("id", onboarding.provision(caller));
    }
}
