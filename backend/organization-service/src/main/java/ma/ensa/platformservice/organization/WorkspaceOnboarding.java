package ma.ensa.platformservice.organization;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import ma.ensa.platformservice.web.ApiException;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class WorkspaceOnboarding {
    public record Progress(int step, String error) {}
    public record Update(@NotNull @Min(1) @Max(3) Integer step, @Pattern(regexp = "SETUP_FAILED") String error) {}

    private final JdbcClient jdbc;
    private final ma.ensa.tiko.context.TenantDatabase tenants;

    public WorkspaceOnboarding(JdbcClient jdbc, ma.ensa.tiko.context.TenantDatabase tenants) {
        this.jdbc = jdbc;
        this.tenants = tenants;
    }

    @Transactional
    public String provisionWorkspace() {
        return provision(administrator(), TenantContextHolder.require().subject());
    }

    @Transactional
    public String provisionFromOnboarding(java.util.UUID organization, String subject) {
        var scope = new TenantContext(subject, "", organization.toString(), "", TenantContext.ORG_ADMIN, List.of(), false);
        return tenants.as(scope, "", () -> provision(organization.toString(), subject));
    }

    private String provision(String organization, String subject) {
        var org = java.util.UUID.fromString(organization);
        jdbc.sql("SELECT id FROM organization WHERE id=? AND status IN ('ACTIVE','PAST_DUE') FOR UPDATE")
                .param(org).query(java.util.UUID.class).optional().orElseThrow(WorkspaceOnboarding::forbidden);
        boolean member = jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM membership WHERE organization_id=? AND user_subject=?
                    AND active AND NOT read_only AND role='ORG_ADMIN')
                """).params(org, subject).query(Boolean.class).single();
        if (!member) throw forbidden();
        jdbc.sql("""
                INSERT INTO site(id,organization_id,name,city,address,short_name,color,tint,opens_at,closes_at,created_at)
                SELECT o.id,o.id,COALESCE(o.workspace_name,o.name),'',o.workspace_address,
                       upper(left(o.name,3)),o.workspace_color,'#e0f4ec',o.workspace_opens_at,o.workspace_closes_at,now()
                FROM organization o WHERE o.id=? AND o.status IN ('ACTIVE','PAST_DUE')
                  AND NOT EXISTS (SELECT 1 FROM site WHERE organization_id=o.id)
                ON CONFLICT (id) DO NOTHING
                """).param(org).update();
        String site = jdbc.sql("SELECT id::text FROM site WHERE organization_id=? AND NOT read_only ORDER BY created_at,id LIMIT 1")
                .param(org).query(String.class).optional().orElseThrow(()->new ApiException(HttpStatus.CONFLICT,"INVALID_TRANSITION"));
        jdbc.sql("""
                INSERT INTO membership_site(membership_id,site_id,organization_id)
                SELECT id,?::uuid,organization_id FROM membership WHERE organization_id=? AND role='ORG_ADMIN'
                ON CONFLICT DO NOTHING
                """).params(site,org).update();
        return site;
    }

    @Transactional(readOnly = true)
    public Progress progress() {
        return load(administrator(), false);
    }

    @Transactional
    public Progress update(Update input) {
        String organization = administrator();
        Progress current = load(organization, true);
        if (input.step() <= current.step()) return current;
        if (input.step() != current.step() + 1) throw new ApiException(HttpStatus.CONFLICT, "INVALID_TRANSITION");
        jdbc.sql("UPDATE organization SET workspace_setup_step = ?, workspace_setup_error = ? WHERE id = ?::uuid")
                .params(input.error() == null ? input.step() : current.step(), input.error(), organization).update();
        return load(organization, false);
    }

    private Progress load(String organization, boolean lock) {
        String query = "SELECT workspace_setup_step, workspace_setup_error FROM organization WHERE id = ?::uuid";
        return jdbc.sql(lock ? query + " FOR UPDATE" : query).param(organization)
                .query((rs, row) -> new Progress(rs.getInt(1), rs.getString(2))).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND"));
    }

    private static ApiException forbidden() { return new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN"); }

    private static String administrator() {
        var caller = TenantContextHolder.require().requireRole(TenantContext.ORG_ADMIN);
        if (!TenantContext.ORG_ADMIN.equals(caller.role())) throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN");
        return caller.organizationId();
    }
}
