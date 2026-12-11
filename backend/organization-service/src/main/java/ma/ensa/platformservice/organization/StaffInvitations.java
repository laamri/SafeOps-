package ma.ensa.platformservice.organization;

import jakarta.validation.Valid;
import ma.ensa.platformservice.config.PlatformProperties;
import ma.ensa.platformservice.email.EmailSender;
import ma.ensa.platformservice.signup.Tokens;
import ma.ensa.platformservice.web.ApiException;
import ma.ensa.tiko.context.Module;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextHolder;
import ma.ensa.tiko.context.TenantDatabase;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@RestController
class StaffInvitations {
    private final JdbcClient jdbc;
    private final TenantDatabase tenants;
    private final EmailSender email;
    private final PlatformProperties properties;

    StaffInvitations(JdbcClient jdbc, TenantDatabase tenants, EmailSender email, PlatformProperties properties) {
        this.jdbc = jdbc;
        this.tenants = tenants;
        this.email = email;
        this.properties = properties;
    }

    @Module(Module.NONE)
    @PostMapping("/api/platform/workspace/invitations")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void invite(@Valid @RequestBody OrganizationDtos.StaffInput input) {
        var caller = TenantContextHolder.require().requireRole(TenantContext.ORG_ADMIN);
        if (!TenantContext.ORG_ADMIN.equals(caller.role())) throw forbidden();
        if (TenantContext.MANAGER.equals(input.role())) caller.requireModule(Module.MANAGER_ROLE);
        UUID organization = UUID.fromString(caller.organizationId());
        jdbc.sql("SELECT id FROM organization WHERE id=? FOR UPDATE").param(organization).query(UUID.class).single();
        if (input.siteIds() == null || input.siteIds().isEmpty()) throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID");
        String recipient = input.email().strip().toLowerCase(Locale.ROOT);
        if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM membership WHERE organization_id=? AND lower(email)=?)")
                .params(organization,recipient).query(Boolean.class).single()) throw new ApiException(HttpStatus.CONFLICT,"EMAIL_TAKEN");
        jdbc.sql("DELETE FROM staff_invitation WHERE organization_id=? AND email=? AND used_at IS NULL")
                .params(organization,recipient).update();
        String token = Tokens.newToken();
        jdbc.sql("""
                INSERT INTO staff_invitation(token_hash,organization_id,email,name,role,expires_at)
                VALUES (?,?,?,?,?,now()+interval '48 hours')
                """).params(Tokens.hash(token),organization,recipient,input.name().strip(),input.role()).update();
        email.send(organization,recipient,"Votre invitation à rejoindre Tiko",
                "Connectez-vous avec cette adresse pour accepter votre invitation. Ce lien expire dans 48 heures.\n\n"
                + properties.publicUrl() + "/join?token=" + token);
    }

    record Acceptance(String token) {}
    record Access(String organizationId, String role) {}

    @Module(Module.NONE)
    @PostMapping("/api/platform/invitations/accept")
    @Transactional
    Access accept(@RequestBody Acceptance input) {
        var caller = TenantContextHolder.require();
        if (!"IDENTITY".equals(caller.role()) || input.token()==null || !input.token().matches("[A-Za-z0-9_-]{43}")) throw forbidden();
        String hash = Tokens.hash(input.token());
        UUID id = tenants.as(caller,hash,() -> jdbc.sql("SELECT organization_id FROM staff_invitation WHERE token_hash=?")
                .param(hash).query(UUID.class).optional().orElseThrow(StaffInvitations::forbidden));
        var scope = new TenantContext(caller.subject(),caller.email(),id.toString(),"ACTIVE",TenantContext.ORG_ADMIN,List.of(),false);
        return tenants.as(scope,"",() -> {
            jdbc.sql("SELECT id FROM organization WHERE id=? FOR UPDATE").param(id).query(UUID.class).single();
            record Pending(String name, String role) {}
            var pending = jdbc.sql("""
                    SELECT i.name,i.role FROM staff_invitation i JOIN organization o ON o.id=i.organization_id
                    WHERE i.token_hash=? AND i.email=? AND i.expires_at>now() AND i.used_at IS NULL
                      AND o.status IN ('ACTIVE','PAST_DUE')
                    FOR UPDATE OF i
                    """).params(hash,caller.email().strip().toLowerCase(Locale.ROOT))
                    .query((rs,row)->new Pending(rs.getString(1),rs.getString(2))).optional().orElseThrow(() -> {
                        // a valid invitation opened while signed in with another account: say so, so the
                        // person can switch accounts (the token holder learns nothing about the address)
                        boolean otherAccount = jdbc.sql("""
                                SELECT count(*) FROM staff_invitation i JOIN organization o ON o.id=i.organization_id
                                WHERE i.token_hash=? AND i.expires_at>now() AND i.used_at IS NULL AND o.status IN ('ACTIVE','PAST_DUE')
                                """).param(hash).query(Long.class).single() > 0;
                        return otherAccount ? new ApiException(HttpStatus.FORBIDDEN,"INVITATION_OTHER_ACCOUNT") : forbidden();
                    });
            record Quota(Integer max, boolean managers) {}
            var quota = jdbc.sql("SELECT p.max_staff, 'MANAGER_ROLE'=ANY(p.modules) FROM plan p JOIN organization o ON o.plan_code=p.code WHERE o.id=?")
                    .param(id).query((rs,row)->new Quota(rs.getObject(1,Integer.class),rs.getBoolean(2))).single();
            if (TenantContext.MANAGER.equals(pending.role()) && !quota.managers()) throw forbidden();
            if (quota.max()!=null && jdbc.sql(OrganizationService.STAFF_COUNTED).query(Long.class).single()>=quota.max())
                throw new ApiException(HttpStatus.CONFLICT,"PLAN_LIMIT");
            UUID member=UUID.randomUUID();
            int inserted=jdbc.sql("""
                    INSERT INTO membership(id,organization_id,user_subject,email,display_name,role,created_at,email_verified)
                    VALUES (?,?,?,?,?,?,now(),true) ON CONFLICT (organization_id,user_subject) DO NOTHING
                    """).params(member,id,caller.subject(),caller.email(),pending.name(),pending.role()).update();
            if (inserted==0) throw new ApiException(HttpStatus.CONFLICT,"EMAIL_TAKEN");
            jdbc.sql("""
                    INSERT INTO membership_site(membership_id,site_id,organization_id)
                    SELECT ?,id,organization_id FROM site WHERE organization_id=? AND NOT read_only
                    """).params(member,id).update();
            jdbc.sql("UPDATE staff_invitation SET used_at=now() WHERE token_hash=?").param(hash).update();
            jdbc.sql("INSERT INTO audit_log(id,organization_id,at,actor,code,detail) VALUES (gen_random_uuid(),?,now(),?,'STAFF_INVITATION_ACCEPTED',?)")
                    .params(id,caller.subject(),pending.role()).update();
            return new Access(id.toString(),pending.role());
        });
    }

    private static ApiException forbidden() { return new ApiException(HttpStatus.FORBIDDEN,"FORBIDDEN"); }
}
