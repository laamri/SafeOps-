package ma.ensa.platformservice.provider;

import ma.ensa.tiko.context.Module;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import ma.ensa.platformservice.provider.ProviderService.OrganizationSummary;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * The provider API (no screen yet), through the gateway like everything else. SUPER_ADMIN and
 * SUPPORT read the list; only SUPER_ADMIN changes a status.
 */
@RestController
@RequestMapping("/api/platform/admin")
public class ProviderController {

    private final ProviderService provider;

    public ProviderController(ProviderService provider) {
        this.provider = provider;
    }

    @Module(Module.NONE)
    @GetMapping("/organizations")
    public List<OrganizationSummary> organizations() {
        return provider.organizations();
    }

    @Module(Module.NONE)
    @GetMapping("/payments-to-review")
    public List<ProviderService.PaymentToReview> paymentsToReview() {
        return provider.paymentsToReview();
    }

    @Module(Module.NONE)
    @PostMapping("/payments-to-review/{eventId}/resolve")
    public List<ProviderService.PaymentToReview> resolve(@PathVariable String eventId) {
        return provider.resolveReview(eventId);
    }

    @Module(Module.NONE)
    @GetMapping("/emails/failed")
    public List<ProviderService.FailedEmail> failedEmails() {
        return provider.failedEmails();
    }

    @Module(Module.NONE)
    @PostMapping("/emails/{id}/resend")
    public List<ProviderService.FailedEmail> resendEmail(@PathVariable UUID id) {
        return provider.resendEmail(id);
    }

    @Module(Module.NONE)
    @PostMapping("/organizations/{id}/suspend")
    public OrganizationSummary suspend(@PathVariable UUID id) {
        return provider.suspend(id);
    }

    @Module(Module.NONE)
    @PostMapping("/organizations/{id}/lift")
    public OrganizationSummary lift(@PathVariable UUID id) {
        return provider.lift(id);
    }

    public record GraceInput(@NotNull LocalDate until) {
    }

    @Module(Module.NONE)
    @PostMapping("/organizations/{id}/extend-grace")
    public OrganizationSummary extendGrace(@PathVariable UUID id, @Valid @RequestBody GraceInput input) {
        return provider.extendGrace(id, input.until());
    }
}
