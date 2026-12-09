package ma.ensa.platformservice.organization;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import ma.ensa.platformservice.web.ApiException;
import ma.ensa.tiko.context.Module;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.time.LocalTime;

@Service
public class WorkspaceSettings {
    public record View(String name, String logoUrl, String color, String contactEmail, String contactPhone,
                       String address, String opensAt, String closesAt, String tenantSlug) {}

    public record Input(@NotBlank @Size(max = 120) String name,
                        @NotNull @Size(max = 600) String logoUrl,
                        @NotNull @Pattern(regexp = "#[0-9a-fA-F]{6}") String color,
                        @NotNull @Email @Size(max = 254) String contactEmail,
                        @NotNull @Size(max = 40) String contactPhone,
                        @NotNull @Size(max = 200) String address,
                        @NotNull @Pattern(regexp = "(?:[01][0-9]|2[0-3]):[0-5][0-9]") String opensAt,
                        @NotNull @Pattern(regexp = "(?:[01][0-9]|2[0-3]):[0-5][0-9]") String closesAt) {}

    private final JdbcClient jdbc;

    public WorkspaceSettings(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public View get() {
        return load(TenantContextHolder.require().requireOrganization(), false);
    }

    @Transactional
    public View save(Input input) {
        TenantContext caller = TenantContextHolder.require().requireRole(TenantContext.ORG_ADMIN);
        if (!TenantContext.ORG_ADMIN.equals(caller.role())) throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN");
        View current = load(caller, true);
        String logo = input.logoUrl().strip();
        if (!current.logoUrl().equals(logo) || !current.color().equalsIgnoreCase(input.color())) {
            caller.requireModule(Module.BRANDING);
        }
        LocalTime open = LocalTime.parse(input.opensAt());
        LocalTime close = LocalTime.parse(input.closesAt());
        if (!open.isBefore(close) || !validLogo(logo)) throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID");
        jdbc.sql("""
                UPDATE organization
                SET workspace_name = ?, workspace_logo_url = ?, workspace_color = ?,
                    workspace_contact_email = ?, workspace_contact_phone = ?, workspace_address = ?,
                    workspace_opens_at = ?, workspace_closes_at = ?
                WHERE id = ?::uuid
                """).params(input.name().strip(), logo, input.color(), input.contactEmail().strip(),
                        input.contactPhone().strip(), input.address().strip(), open, close, caller.organizationId()).update();
        return load(caller, false);
    }

    private View load(TenantContext caller, boolean lock) {
        String sql = """
                SELECT coalesce(workspace_name, name) AS display_name, workspace_logo_url, workspace_color,
                       workspace_contact_email, workspace_contact_phone, workspace_address,
                       workspace_opens_at, workspace_closes_at
                FROM organization WHERE id = ?::uuid
                """;
        return jdbc.sql(lock ? sql + " FOR UPDATE" : sql).param(caller.organizationId())
                .query((row, index) -> new View(row.getString("display_name"), row.getString("workspace_logo_url"),
                        row.getString("workspace_color"), row.getString("workspace_contact_email"),
                        row.getString("workspace_contact_phone"), row.getString("workspace_address"),
                        row.getObject("workspace_opens_at", LocalTime.class).toString(),
                        row.getObject("workspace_closes_at", LocalTime.class).toString(), "org-" + caller.organizationId()))
                .optional().orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND"));
    }

    private static boolean validLogo(String value) {
        if (value.isEmpty()) return true;
        try {
            URI uri = URI.create(value);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
