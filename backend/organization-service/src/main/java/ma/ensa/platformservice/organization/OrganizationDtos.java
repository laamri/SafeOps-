package ma.ensa.platformservice.organization;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** The shapes the web app reads (same field names as its api.ts types). */
public final class OrganizationDtos {

    private OrganizationDtos() {
    }

    public record PlanView(String code, int rank, Integer maxSites, Integer maxStaff, List<String> modules, Integer monthlyPrice) {
    }

    public record OrganizationView(UUID id, String name, String type, String plan, String pendingPlan, String status,
                                   String suspensionReason, LocalDate dueDate, OffsetDateTime createdAt, boolean selectionRequired) {
    }

    public record UserView(String name, String initials, String role, List<String> siteIds, boolean readOnly) {
    }

    /** organization and plan are null when the user belongs to no organization. */
    /** billing: the banner every member sees, computed on the server's clock (null without an organization). */
    public record Me(UserView user, OrganizationView org, PlanView plan, ma.ensa.platformservice.billing.OrganizationBilling.Notice billing) {
    }

    public record SiteView(UUID id, UUID orgId, String name, String city, String address, String shortName,
                           String color, String tint, String opensAt, String closesAt, boolean readOnly) {
    }

    static final String HOUR = "([01]\\d|2[0-3]):[0-5]\\d";
    static final String COLOR = "#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?";

    public record SiteInput(
            @NotBlank @Size(max = 120) String name,
            @NotBlank @Size(max = 80) String city,
            @NotBlank @Size(max = 200) String address,
            @Size(max = 3) String shortName,
            @NotNull @Pattern(regexp = HOUR) String opensAt,
            @NotNull @Pattern(regexp = HOUR) String closesAt,
            @Pattern(regexp = COLOR) String color,
            @Pattern(regexp = COLOR) String tint) {
    }

    public record StaffMember(UUID id, String name, String email, String role, List<String> siteIds, boolean active,
                              boolean readOnly, boolean you) {
    }

    public record StaffInput(
            @NotBlank @Size(max = 120) String name,
            @NotBlank @Email @Size(max = 254) String email,
            // an invitation creates an AGENT or a MANAGER; an ORG_ADMIN is a promotion (RoleInput)
            @NotBlank @Pattern(regexp = "AGENT|MANAGER") String role,
            List<UUID> siteIds) {
    }

    /** A role change. siteIds: for AGENT and MANAGER (an ORG_ADMIN is assigned to every site). */
    public record RoleInput(@NotBlank @Pattern(regexp = "AGENT|MANAGER|ORG_ADMIN") String role, List<UUID> siteIds) {
    }

    /** The temporary password is shown once, to the admin who invited, and never stored by the platform. */
    public record Invitation(StaffMember member, String temporaryPassword) {
    }

    public record ActiveInput(@NotNull Boolean active) {
    }
}
