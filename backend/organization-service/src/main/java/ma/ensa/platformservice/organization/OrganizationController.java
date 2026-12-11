package ma.ensa.platformservice.organization;

import ma.ensa.tiko.context.Module;

import jakarta.validation.Valid;
import ma.ensa.platformservice.organization.OrganizationDtos.ActiveInput;
import ma.ensa.platformservice.organization.OrganizationDtos.Invitation;
import ma.ensa.platformservice.organization.OrganizationDtos.Me;
import ma.ensa.platformservice.organization.OrganizationDtos.SiteInput;
import ma.ensa.platformservice.organization.OrganizationDtos.SiteView;
import ma.ensa.platformservice.organization.OrganizationDtos.StaffInput;
import ma.ensa.platformservice.organization.OrganizationDtos.StaffMember;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** The organization space, through the api-gateway (signed caller context). */
@RestController
@RequestMapping("/api/platform")
public class OrganizationController {

    private final OrganizationService organizations;
    private final WorkspaceSettings workspace;
    private final WorkspaceOnboarding onboarding;

    public OrganizationController(OrganizationService organizations, WorkspaceSettings workspace, WorkspaceOnboarding onboarding) {
        this.organizations = organizations;
        this.workspace = workspace;
        this.onboarding = onboarding;
    }

    @Module(Module.NONE)
    @GetMapping("/me")
    public Me me() {
        return organizations.me();
    }

    @Module(Module.NONE)
    @GetMapping("/workspace")
    public WorkspaceSettings.View workspace() {
        return workspace.get();
    }

    @Module(Module.NONE)
    @PutMapping("/workspace")
    public WorkspaceSettings.View saveWorkspace(@Valid @RequestBody WorkspaceSettings.Input input) {
        return workspace.save(input);
    }

    @Module(Module.NONE)
    @GetMapping("/workspace/onboarding")
    public WorkspaceOnboarding.Progress onboarding() {
        return onboarding.progress();
    }

    @Module(Module.NONE)
    @PutMapping("/workspace/onboarding")
    public WorkspaceOnboarding.Progress updateOnboarding(@Valid @RequestBody WorkspaceOnboarding.Update input) {
        return onboarding.update(input);
    }

    @Module(Module.NONE)
    @GetMapping("/sites")
    public List<SiteView> sites() {
        return organizations.sites();
    }

    @Module(Module.NONE)
    @PostMapping("/sites")
    @ResponseStatus(HttpStatus.CREATED)
    public SiteView createSite(@Valid @RequestBody SiteInput input) {
        return organizations.createSite(input);
    }

    @Module(Module.NONE)
    @PutMapping("/sites/{id}")
    public SiteView updateSite(@PathVariable UUID id, @Valid @RequestBody SiteInput input) {
        return organizations.updateSite(id, input);
    }

    @Module(Module.NONE)
    @GetMapping("/staff")
    public List<StaffMember> staff() {
        return organizations.staff();
    }

    @Module(Module.NONE)
    @PostMapping("/staff")
    @ResponseStatus(HttpStatus.CREATED)
    public Invitation invite(@Valid @RequestBody StaffInput input) {
        return organizations.invite(input);
    }

    @Module(Module.NONE)
    @PutMapping("/staff/{id}/role")
    public List<StaffMember> changeRole(@PathVariable UUID id, @Valid @RequestBody OrganizationDtos.RoleInput input) {
        return organizations.changeRole(id, input.role(), input.siteIds());
    }

    @Module(Module.NONE)
    @org.springframework.web.bind.annotation.DeleteMapping("/staff/{id}")
    public List<StaffMember> remove(@PathVariable UUID id) {
        return organizations.remove(id);
    }

    @Module(Module.NONE)
    @PutMapping("/staff/{id}/active")
    public List<StaffMember> setActive(@PathVariable UUID id, @Valid @RequestBody ActiveInput input) {
        return organizations.setActive(id, input.active());
    }
}
