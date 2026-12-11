package ma.ensa.platformservice.organization;

import ma.ensa.platformservice.web.ApiException;
import ma.ensa.tiko.context.Module;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantDatabase;
import ma.ensa.tiko.context.TenantSlug;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
public class PublicWorkspaceController {
    private static final TenantContext LOOKUP = new TenantContext("", "", "", "", "PUBLIC_WORKSPACE", List.of(), false);
    private final JdbcClient jdbc;
    private final TenantDatabase tenants;

    public PublicWorkspaceController(JdbcClient jdbc, TenantDatabase tenants) {
        this.jdbc = jdbc;
        this.tenants = tenants;
    }

    public record Card(String name, String logoUrl, String color, String contactEmail, String contactPhone, String address,
                       String opensAt, String closesAt) {}

    @Module(Module.NONE)
    @GetMapping("/api/public/organizations/{slug}")
    @Transactional(readOnly = true)
    public Card get(@PathVariable String slug) {
        var id = TenantSlug.parse(slug).orElseThrow(PublicWorkspaceController::notFound);
        return tenants.as(LOOKUP, id.toString(), () -> jdbc.sql("""
                SELECT coalesce(workspace_name, name), workspace_logo_url, workspace_color,
                       workspace_contact_email, workspace_contact_phone, workspace_address,
                       to_char(workspace_opens_at, 'HH24:MI'), to_char(workspace_closes_at, 'HH24:MI')
                FROM organization WHERE id = ?
                """).param(id).query((rs, i) -> new Card(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8)))
                .optional().orElseThrow(PublicWorkspaceController::notFound));
    }

    private static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND");
    }
}
