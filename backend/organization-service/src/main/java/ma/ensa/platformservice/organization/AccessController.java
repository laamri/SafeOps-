package ma.ensa.platformservice.organization;

import ma.ensa.tiko.context.Module;
import ma.ensa.tiko.context.TenantContextHolder;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
class AccessController {
    private final JdbcClient jdbc;

    AccessController(JdbcClient jdbc) { this.jdbc = jdbc; }

    record Membership(String organizationId, String name, String role) {}

    @Module(Module.NONE)
    @GetMapping("/api/platform/access")
    List<Membership> access() {
        var caller = TenantContextHolder.require();
        return jdbc.sql("""
                SELECT o.id::text, COALESCE(o.workspace_name,o.name), m.role
                FROM membership m JOIN organization o ON o.id=m.organization_id
                WHERE m.user_subject=? AND m.active
                ORDER BY COALESCE(o.workspace_name,o.name),o.id
                """).param(caller.subject()).query((rs,row) -> new Membership(rs.getString(1),rs.getString(2),rs.getString(3))).list();
    }
}
