package ma.ensa.tiko.context;

import java.util.Arrays;
import java.util.List;

/**
 * Who is calling, as the api-gateway established it from the token and the platform database:
 * the user, the organization they act for (with its status), their role there, and the sites
 * they are explicitly assigned to. An ORG_ADMIN is assigned to every site of the organization.
 *
 * @param organizationId empty when the user belongs to no organization yet
 * @param readOnly       the membership was kept read-only after a downgrade
 */
public record TenantContext(String subject, String email, String organizationId, String organizationStatus,
                            String role, List<String> siteIds, boolean readOnly, List<String> modules) {

    public static final String CITIZEN = "CITIZEN";
    public static final String AGENT = "AGENT";
    public static final String MANAGER = "MANAGER";
    public static final String ORG_ADMIN = "ORG_ADMIN";
    /** The provider's own staff: they belong to no organization and never see organization data. */
    public static final String SUPER_ADMIN = "SUPER_ADMIN";
    public static final String SUPPORT = "SUPPORT";
    /** A backend service calling another one (the gateway asking the platform). */
    public static final String SERVICE = "SERVICE";

    public TenantContext {
        subject = clean(subject);
        email = clean(email);
        organizationId = clean(organizationId);
        organizationStatus = clean(organizationStatus);
        role = clean(role);
        siteIds = siteIds == null ? List.of() : siteIds.stream().map(TenantContext::clean).filter(s -> !s.isEmpty()).sorted().toList();
        modules = modules == null ? List.of() : modules.stream().map(TenantContext::clean).filter(s -> !s.isEmpty()).distinct().sorted().toList();
    }

    /** Without modules (a caller whose plan has none, or a test that needs none). */
    public TenantContext(String subject, String email, String organizationId, String organizationStatus,
                         String role, List<String> siteIds, boolean readOnly) {
        this(subject, email, organizationId, organizationStatus, role, siteIds, readOnly, List.of());
    }

    /** The same caller with the modules of their organization's plan. */
    public TenantContext withModules(List<String> planModules) {
        return new TenantContext(subject, email, organizationId, organizationStatus, role, siteIds, readOnly, planModules);
    }

    public boolean hasModule(String module) {
        return modules.contains(module);
    }

    /**
     * THE module check, shared by every service: the plan's optional modules travel in the
     * signed context (resolved from the plan table on every request by the gateway). A plan only
     * reduces rights: without the module, 403 MODULE_LOCKED.
     */
    public TenantContext requireModule(String module) {
        if (!isService() && !hasModule(module)) {
            throw new TenantAccessException(403, "MODULE_LOCKED");
        }
        return this;
    }

    public static TenantContext service(String name) {
        return new TenantContext(name, "", "", "", SERVICE, List.of(), false, List.of());
    }

    public boolean isService() {
        return SERVICE.equals(role);
    }

    public boolean hasOrganization() {
        return !organizationId.isEmpty();
    }

    /** The organization may be used (status ACTIVE or PAST_DUE: a late payment keeps full access). */
    public boolean organizationUsable() {
        return "ACTIVE".equals(organizationStatus) || "PAST_DUE".equals(organizationStatus);
    }

    public TenantContext requireOrganization() {
        if (!hasOrganization()) {
            throw new TenantAccessException(403, "NO_ORGANIZATION");
        }
        return this;
    }

    /** Authorization by role. Isolation (which rows) is NOT done here: the database does it. */
    public TenantContext requireRole(String... allowed) {
        requireOrganization();
        // the provider's support, inside an organization that granted access: reads what the
        // organization's staff read; the shared filter refuses every write of a SUPPORT caller
        if (SUPPORT.equals(role)) {
            return this;
        }
        if (Arrays.stream(allowed).noneMatch(role::equals)) {
            throw new TenantAccessException(403, "FORBIDDEN");
        }
        return this;
    }

    public TenantContext requireCitizen() {
        if (!CITIZEN.equals(role) || subject.isEmpty()) {
            throw new TenantAccessException(403, "FORBIDDEN");
        }
        return this;
    }

    /** The provider's staff only (no organization): SUPER_ADMIN, SUPPORT. */
    public TenantContext requirePlatformRole(String... allowed) {
        if (hasOrganization() || Arrays.stream(allowed).noneMatch(role::equals)) {
            throw new TenantAccessException(403, "FORBIDDEN");
        }
        return this;
    }

    private static String clean(String value) {
        // a header value can never carry a line break (it would forge another header)
        return value == null ? "" : value.replaceAll("[\\r\\n]", "").trim();
    }
}
