package ma.ensa.platformservice.billing;

import ma.ensa.tiko.context.Module;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The organization's billing (ORG_ADMIN). These routes stay reachable while the organization is
 * suspended (tiko.context.write-exempt-paths): an admin must be able to pay. The billing rules
 * themselves refuse what a status forbids (no plan change while PAST_DUE or SUSPENDED).
 */
@RestController
@RequestMapping("/api/platform/billing")
public class BillingController {

    private final OrganizationBilling billing;

    public BillingController(OrganizationBilling billing) {
        this.billing = billing;
    }

    @Module(Module.NONE)
    @GetMapping
    public OrganizationBilling.Overview overview() {
        return billing.overview();
    }

    /** Opens the payment provider's checkout for everything owed; answers where to send the browser. */
    @Module(Module.NONE)
    @PostMapping("/checkout")
    public Map<String, String> checkout() {
        return Map.of("redirectUrl", billing.checkout().redirectUrl());
    }

    @Module(Module.NONE)
    @GetMapping("/plan-change")
    public PlanChanges.Change preview(@RequestParam String plan) {
        return billing.preview(plan);
    }

    public record PlanInput(@NotBlank String plan) {
    }

    @Module(Module.NONE)
    @PostMapping("/plan-change")
    public PlanChanges.Change change(@Valid @RequestBody PlanInput input) {
        return billing.change(input.plan());
    }

    public record CancelInput(@NotNull Boolean cancel) {
    }

    @Module(Module.NONE)
    @PostMapping("/cancellation")
    public OrganizationBilling.Overview cancellation(@Valid @RequestBody CancelInput input) {
        return billing.cancelAtPeriodEnd(input.cancel());
    }

    @Module(Module.NONE)
    @GetMapping("/downgrade-choice")
    public PlanChanges.Choice choice() {
        return billing.choice();
    }

    public record ChoiceInput(@NotNull List<UUID> siteIds, @NotNull List<UUID> staffIds) {
    }

    @Module(Module.NONE)
    @PostMapping("/downgrade-choice")
    public PlanChanges.Choice confirm(@Valid @RequestBody ChoiceInput input) {
        return billing.confirm(input.siteIds(), input.staffIds());
    }
}
