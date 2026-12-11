package ma.ensa.platformservice.organization;

import ma.ensa.platformservice.identity.IdentityProvider;
import ma.ensa.platformservice.organization.OrganizationDtos.Invitation;
import ma.ensa.platformservice.organization.OrganizationDtos.Me;
import ma.ensa.platformservice.organization.OrganizationDtos.OrganizationView;
import ma.ensa.platformservice.organization.OrganizationDtos.PlanView;
import ma.ensa.platformservice.organization.OrganizationDtos.SiteInput;
import ma.ensa.platformservice.organization.OrganizationDtos.SiteView;
import ma.ensa.platformservice.organization.OrganizationDtos.StaffInput;
import ma.ensa.platformservice.organization.OrganizationDtos.StaffMember;
import ma.ensa.platformservice.organization.OrganizationDtos.UserView;
import ma.ensa.platformservice.web.ApiException;
import ma.ensa.tiko.context.Module;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static ma.ensa.tiko.context.TenantContext.MANAGER;
import static ma.ensa.tiko.context.TenantContext.ORG_ADMIN;

/**
 * The organization space as seen by its staff: who am I, the sites, the team.
 * <p>
 * Isolation is NOT checked here: every query goes through PostgreSQL row-level security with the
 * caller's organization, role and sites (V2). This class checks roles, plan limits and business
 * rules only (an organization always keeps one active ORG_ADMIN).
 */
@Service
@Transactional
public class OrganizationService {

    static final String DEFAULT_COLOR = "#1fa38a";
    static final String DEFAULT_TINT = "#e0f4ec";

    private final JdbcClient jdbc;
    private final IdentityProvider identity;
    private final ma.ensa.platformservice.billing.OrganizationBilling billing;
    private final Clock clock;

    public OrganizationService(JdbcClient jdbc, IdentityProvider identity, Clock clock, ma.ensa.platformservice.billing.OrganizationBilling billing) {
        this.jdbc = jdbc;
        this.identity = identity;
        this.billing = billing;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- me

    @Transactional(readOnly = true)
    public Me me() {
        TenantContext caller = TenantContextHolder.require();
        if (!caller.hasOrganization()) {
            String name = caller.email().isEmpty() ? caller.subject() : caller.email();
            return new Me(new UserView(name, initials(name), caller.role(), List.of(), false), null, null, null);
        }
        OrganizationView org = jdbc.sql("SELECT * FROM organization WHERE id = ?::uuid").param(caller.organizationId())
                .query(OrganizationService::organization).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND"));
        String name = jdbc.sql("SELECT display_name FROM membership WHERE organization_id = ?::uuid AND user_subject = ?")
                .params(caller.organizationId(), caller.subject()).query(String.class).optional().orElse(caller.email());
        return new Me(new UserView(name, initials(name), caller.role(), caller.siteIds(), caller.readOnly()), org, plan(org.plan()),
                billing.notice(org.id()));
    }

    // ---------------------------------------------------------------- sites

    @Transactional(readOnly = true)
    public List<SiteView> sites() {
        TenantContextHolder.require().requireOrganization();
        return jdbc.sql("SELECT * FROM site ORDER BY created_at, name").query(OrganizationService::site).list();
    }

    public SiteView createSite(SiteInput input) {
        TenantContext caller = TenantContextHolder.require().requireRole(ORG_ADMIN);
        PlanView plan = currentPlan(caller);
        long used = jdbc.sql("SELECT count(*) FROM site WHERE NOT read_only").query(Long.class).single();
        if (plan.maxSites() != null && used >= plan.maxSites()) {
            throw new ApiException(HttpStatus.CONFLICT, "PLAN_LIMIT");
        }
        boolean branded = caller.hasModule(Module.BRANDING);
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO site (id, organization_id, name, city, address, short_name, color, tint, opens_at, closes_at, created_at)
                        VALUES (?, ?::uuid, ?, ?, ?, ?, ?, ?, ?::time, ?::time, ?)""")
                .params(id, caller.organizationId(), input.name().trim(), input.city().trim(), input.address().trim(),
                        shortName(input), branded && input.color() != null ? input.color() : DEFAULT_COLOR,
                        branded && input.tint() != null ? input.tint() : DEFAULT_TINT,
                        input.opensAt(), input.closesAt(), OffsetDateTime.now(clock))
                .update();
        // an ORG_ADMIN is assigned to every site explicitly, including the new one
        jdbc.sql("""
                        INSERT INTO membership_site (membership_id, site_id, organization_id)
                        SELECT id, ?, organization_id FROM membership WHERE role = 'ORG_ADMIN' AND active""")
                .param(id).update();
        audit(caller, "SITE_CREATED", input.name().trim());
        return site(id);
    }

    public SiteView updateSite(UUID id, SiteInput input) {
        TenantContext caller = TenantContextHolder.require().requireRole(ORG_ADMIN);
        SiteView current = site(id);
        boolean colorChanged = (input.color() != null && !input.color().equalsIgnoreCase(current.color()))
                || (input.tint() != null && !input.tint().equalsIgnoreCase(current.tint()));
        if (colorChanged) {
            caller.requireModule(Module.BRANDING);
        }
        if (current.readOnly()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "READ_ONLY");
        }
        jdbc.sql("""
                        UPDATE site SET name = ?, city = ?, address = ?, short_name = ?, opens_at = ?::time, closes_at = ?::time,
                               color = ?, tint = ? WHERE id = ?""")
                .params(input.name().trim(), input.city().trim(), input.address().trim(), shortName(input), input.opensAt(),
                        input.closesAt(), input.color() == null ? current.color() : input.color(),
                        input.tint() == null ? current.tint() : input.tint(), id)
                .update();
        audit(caller, "SITE_UPDATED", input.name().trim());
        return site(id);
    }

    private SiteView site(UUID id) {
        // same answer for "does not exist" and "not yours"
        return jdbc.sql("SELECT * FROM site WHERE id = ?").param(id).query(OrganizationService::site).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND"));
    }

    // ---------------------------------------------------------------- staff

    /**
     * Staff counted against the plan limit: active, not read-only, and NOT ORG_ADMIN (the
     * organization's administrators never count). The limits themselves live in the plan table.
     */
    public static final String STAFF_COUNTED = "SELECT count(*) FROM membership WHERE active AND NOT read_only AND role <> 'ORG_ADMIN'";

    static final String STAFF_SQL = """
            SELECT m.id, m.display_name, m.email, m.role, m.active, m.read_only, m.user_subject,
                   coalesce(array_agg(ms.site_id::text ORDER BY ms.site_id) FILTER (WHERE ms.site_id IS NOT NULL), '{}') AS site_ids
            FROM membership m LEFT JOIN membership_site ms ON ms.membership_id = m.id
                 -- only the sites the caller may see (row-level security on site): a MANAGER of
                 -- site 1 does not learn the other sites a colleague is assigned to
                 AND EXISTS (SELECT 1 FROM site s WHERE s.id = ms.site_id)
            """;

    @Transactional(readOnly = true)
    public List<StaffMember> staff() {
        TenantContext caller = TenantContextHolder.require().requireRole(MANAGER, ORG_ADMIN);
        // row-level security: an ORG_ADMIN sees everyone, a MANAGER the members of their own sites
        return jdbc.sql(STAFF_SQL + " WHERE m.organization_id = ?::uuid GROUP BY m.id ORDER BY m.created_at, (m.role = 'ORG_ADMIN') DESC, m.display_name")
                .param(caller.organizationId())
                .query((rs, i) -> member(rs, caller)).list();
    }

    /** Creates the account (temporary password, to change at first login) and the membership. */
    public Invitation invite(StaffInput input) {
        TenantContext caller = TenantContextHolder.require().requireRole(ORG_ADMIN);
        PlanView plan = currentPlan(caller);
        if (MANAGER.equals(input.role())) {
            caller.requireModule(Module.MANAGER_ROLE);
        }
        long active = jdbc.sql(STAFF_COUNTED).query(Long.class).single();
        if (!ORG_ADMIN.equals(input.role()) && plan.maxStaff() != null && active >= plan.maxStaff()) {
            throw new ApiException(HttpStatus.CONFLICT, "PLAN_LIMIT");
        }
        String email = input.email().trim().toLowerCase(Locale.ROOT);
        List<UUID> sites = ORG_ADMIN.equals(input.role())
                ? jdbc.sql("SELECT id FROM site").query(UUID.class).list()
                : input.siteIds() == null ? List.of() : input.siteIds().stream().distinct().toList();
        if (!ORG_ADMIN.equals(input.role())) {
            long visible = sites.isEmpty() ? 0 : jdbc.sql("SELECT count(*) FROM site WHERE id = ANY (?)")
                    .param(sites.toArray(UUID[]::new)).query(Long.class).single();
            if (sites.isEmpty() || visible != sites.size()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID");
            }
        }
        if (jdbc.sql("SELECT count(*) FROM membership WHERE email = ?").param(email).query(Long.class).single() > 0) {
            throw new ApiException(HttpStatus.CONFLICT, "EMAIL_TAKEN");
        }
        IdentityProvider.Invitation account = identity.inviteUser(email, input.name().trim());
        try {
            UUID id = UUID.randomUUID();
            jdbc.sql("""
                            INSERT INTO membership (id, organization_id, user_subject, email, display_name, role, created_at)
                            VALUES (?, ?::uuid, ?, ?, ?, ?, ?)""")
                    .params(id, caller.organizationId(), account.subject(), email, input.name().trim(), input.role(), OffsetDateTime.now(clock))
                    .update();
            for (UUID site : sites) {
                jdbc.sql("INSERT INTO membership_site (membership_id, site_id, organization_id) VALUES (?, ?, ?::uuid)")
                        .params(id, site, caller.organizationId()).update();
            }
            audit(caller, "STAFF_INVITED", input.name().trim() + " (" + input.role() + ")");
            StaffMember member = jdbc.sql(STAFF_SQL + " WHERE m.id = ? GROUP BY m.id").param(id)
                    .query((rs, i) -> member(rs, caller)).single();
            return new Invitation(member, account.temporaryPassword());
        } catch (RuntimeException e) {
            identity.deleteUserQuietly(account.subject());
            throw e;
        }
    }

    /**
     * Deactivates or reactivates a membership (the account itself is not touched: the user simply
     * gets no organization context any more). An organization always keeps one active ORG_ADMIN.
     */
    /**
     * Promotes or demotes a member. MANAGER needs the MANAGER_ROLE module; a demotion to counted
     * staff needs room in the plan; the last active ORG_ADMIN cannot be demoted (409 LAST_ADMIN,
     * also refused by the database).
     */
    public List<StaffMember> changeRole(UUID id, String role, List<UUID> siteIds) {
        TenantContext caller = TenantContextHolder.require().requireRole(ORG_ADMIN);
        Member target = member(id);
        if (role.equals(target.role())) {
            return staff();
        }
        if (MANAGER.equals(role)) {
            caller.requireModule(Module.MANAGER_ROLE);
        }
        if (ORG_ADMIN.equals(target.role()) && target.active() && activeAdmins() <= 1) {
            throw new ApiException(HttpStatus.CONFLICT, "LAST_ADMIN");
        }
        if (ORG_ADMIN.equals(target.role()) && target.active()) {
            Integer max = currentPlan(caller).maxStaff();
            if (max != null && jdbc.sql(STAFF_COUNTED).query(Long.class).single() >= max) {
                throw new ApiException(HttpStatus.CONFLICT, "PLAN_LIMIT");
            }
        }
        List<UUID> sites = ORG_ADMIN.equals(role) ? jdbc.sql("SELECT id FROM site").query(UUID.class).list()
                : siteIds == null || siteIds.isEmpty() ? List.of() : siteIds.stream().distinct().toList();
        if (!ORG_ADMIN.equals(role)) {
            long visible = sites.isEmpty() ? 0 : jdbc.sql("SELECT count(*) FROM site WHERE id = ANY (?)").param(sites.toArray(UUID[]::new)).query(Long.class).single();
            if (sites.isEmpty() || visible != sites.size()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID");
            }
        }
        jdbc.sql("UPDATE membership SET role = ? WHERE id = ?").params(role, id).update();
        jdbc.sql("DELETE FROM membership_site WHERE membership_id = ?").param(id).update();
        for (UUID site : sites) {
            jdbc.sql("INSERT INTO membership_site (membership_id, site_id, organization_id) VALUES (?, ?, ?::uuid)")
                    .params(id, site, caller.organizationId()).update();
        }
        audit(caller, "STAFF_ROLE_CHANGED", id + " " + target.role() + " -> " + role);
        return staff();
    }

    /** Removes a member from the organization (their account goes if it belongs to no other organization). */
    public List<StaffMember> remove(UUID id) {
        TenantContext caller = TenantContextHolder.require().requireRole(ORG_ADMIN);
        Member target = member(id);
        if (target.subject().equals(caller.subject())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN");
        }
        if (ORG_ADMIN.equals(target.role()) && target.active() && activeAdmins() <= 1) {
            throw new ApiException(HttpStatus.CONFLICT, "LAST_ADMIN");
        }
        jdbc.sql("DELETE FROM email_verification WHERE membership_id = ?").param(id).update();
        jdbc.sql("DELETE FROM membership_site WHERE membership_id = ?").param(id).update();
        jdbc.sql("DELETE FROM membership WHERE id = ?").param(id).update();
        boolean elsewhere = jdbc.sql("SELECT count(*) FROM membership WHERE user_subject = ?").param(target.subject()).query(Long.class).single() > 0;
        audit(caller, "STAFF_REMOVED", id + " " + target.role());
        if (!elsewhere) {
            identity.deleteUserQuietly(target.subject());
        }
        return staff();
    }

    record Member(String subject, String role, boolean active) {
    }

    private Member member(UUID id) {
        return jdbc.sql("SELECT user_subject, role, active FROM membership WHERE id = ?").param(id)
                .query((rs, i) -> new Member(rs.getString(1), rs.getString(2), rs.getBoolean(3))).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND"));
    }

    private long activeAdmins() {
        return jdbc.sql("SELECT count(*) FROM membership WHERE role = 'ORG_ADMIN' AND active").query(Long.class).single();
    }

    public List<StaffMember> setActive(UUID id, boolean active) {
        TenantContext caller = TenantContextHolder.require().requireRole(ORG_ADMIN);
        record Target(String subject, String role, boolean active) {
        }
        Target target = jdbc.sql("SELECT user_subject, role, active FROM membership WHERE id = ?").param(id)
                .query((rs, i) -> new Target(rs.getString(1), rs.getString(2), rs.getBoolean(3))).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND"));
        if (target.subject().equals(caller.subject())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN");
        }
        if (!active && ORG_ADMIN.equals(target.role())) {
            long admins = jdbc.sql("SELECT count(*) FROM membership WHERE role = 'ORG_ADMIN' AND active").query(Long.class).single();
            if (admins <= 1) {
                throw new ApiException(HttpStatus.CONFLICT, "LAST_ADMIN");
            }
        }
        if (active && !target.active() && !ORG_ADMIN.equals(target.role())) {
            Integer max = currentPlan(caller).maxStaff();
            long used = jdbc.sql(STAFF_COUNTED).query(Long.class).single();
            if (max != null && used >= max) {
                throw new ApiException(HttpStatus.CONFLICT, "PLAN_LIMIT");
            }
        }
        jdbc.sql("UPDATE membership SET active = ? WHERE id = ?").params(active, id).update();
        audit(caller, active ? "STAFF_REACTIVATED" : "STAFF_DEACTIVATED", id.toString());
        return staff();
    }

    // ---------------------------------------------------------------- helpers

    private PlanView currentPlan(TenantContext caller) {
        String code = jdbc.sql("SELECT plan_code FROM organization WHERE id = ?::uuid").param(caller.organizationId())
                .query(String.class).optional().orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND"));
        return plan(code);
    }

    PlanView plan(String code) {
        return jdbc.sql("SELECT * FROM plan WHERE code = ?").param(code)
                .query((rs, i) -> new PlanView(rs.getString("code"), rs.getInt("rank"), (Integer) rs.getObject("max_sites"),
                        (Integer) rs.getObject("max_staff"), Arrays.asList((String[]) rs.getArray("modules").getArray()),
                        (Integer) rs.getObject("monthly_price_minor")))
                .single();
    }

    private void audit(TenantContext caller, String code, String detail) {
        jdbc.sql("INSERT INTO audit_log (id, organization_id, at, actor, code, detail) VALUES (?, ?::uuid, ?, ?, ?, ?)")
                .params(UUID.randomUUID(), caller.organizationId(), OffsetDateTime.now(clock),
                        caller.email().isEmpty() ? caller.subject() : caller.email(), code, detail)
                .update();
    }

    private static StaffMember member(ResultSet rs, TenantContext caller) throws SQLException {
        return new StaffMember((UUID) rs.getObject("id"), rs.getString("display_name"), rs.getString("email"), rs.getString("role"),
                Arrays.asList((String[]) rs.getArray("site_ids").getArray()), rs.getBoolean("active"), rs.getBoolean("read_only"),
                caller.subject().equals(rs.getString("user_subject")));
    }

    static OrganizationView organization(ResultSet rs, int i) throws SQLException {
        return new OrganizationView((UUID) rs.getObject("id"), rs.getString("name"), rs.getString("type"), rs.getString("plan_code"),
                rs.getString("pending_plan_code"), rs.getString("status"), rs.getString("suspension_reason"),
                rs.getObject("due_date", LocalDate.class), rs.getObject("created_at", OffsetDateTime.class), rs.getBoolean("selection_required"));
    }

    static SiteView site(ResultSet rs, int i) throws SQLException {
        return new SiteView((UUID) rs.getObject("id"), (UUID) rs.getObject("organization_id"), rs.getString("name"),
                rs.getString("city"), rs.getString("address"), rs.getString("short_name"), rs.getString("color"), rs.getString("tint"),
                rs.getString("opens_at").substring(0, 5), rs.getString("closes_at").substring(0, 5), rs.getBoolean("read_only"));
    }

    private static String shortName(SiteInput input) {
        String given = input.shortName() == null ? "" : input.shortName().trim();
        return (given.isEmpty() ? initials(input.name()) : given).toUpperCase(Locale.ROOT);
    }

    static String initials(String name) {
        String letters = Arrays.stream(name.trim().split("\\s+")).filter(p -> !p.isEmpty())
                .map(p -> p.substring(0, 1)).reduce("", String::concat);
        return letters.isEmpty() ? "?" : letters.substring(0, Math.min(2, letters.length())).toUpperCase(Locale.ROOT);
    }
}
