package ma.ensa.user;

import ma.ensa.tiko.context.Module;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CitizenProfileController {
    public record Profile(String email) {}

    @Module(Module.NONE)
    @GetMapping("/api/citizen/me")
    public Profile me() {
        TenantContext citizen = TenantContextHolder.require().requireCitizen();
        return new Profile(citizen.email());
    }
}
