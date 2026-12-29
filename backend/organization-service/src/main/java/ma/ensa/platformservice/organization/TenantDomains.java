package ma.ensa.platformservice.organization;

import ma.ensa.platformservice.web.ApiException;
import ma.ensa.tiko.context.Module;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextHolder;
import ma.ensa.tiko.context.TenantDatabase;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import javax.naming.directory.InitialDirContext;
import java.net.IDN;
import java.util.Hashtable;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@RestController
class TenantDomains {
    private final JdbcClient jdbc;
    private final TenantDatabase tenants;
    private final String domain;
    private final TenantEdge edge;

    private final String scheme;
    private final String port;

    TenantDomains(JdbcClient jdbc, TenantDatabase tenants, TenantEdge edge, @Value("${tiko.tenant.domain:}") String domain,
                  @Value("${tiko.tenant.scheme:https}") String scheme, @Value("${tiko.tenant.port:}") String port) {
        this.jdbc = jdbc;
        this.scheme = scheme.strip();
        this.port = port.strip();
        this.tenants = tenants;
        this.edge = edge;
        this.domain = domain.strip().toLowerCase(Locale.ROOT);
    }

    record Domain(String host, String state, String dnsName, String dnsValue) {}
    record DomainInput(String host) {}
    record Activation(String host, UUID challenge) {}
    record Address(String tenantId, String slug) {}
    record PublicAddress(String handle, String url) {}
    record AddressInput(String handle) {}

    /** The organization's own address, {@code <handle>.<tenant domain>}: where its citizens go. */
    @Module(Module.NONE)
    @GetMapping("/api/platform/workspace/address")
    PublicAddress address() {
        UUID organization = admin();
        return publicAddress(jdbc.sql("SELECT handle FROM organization WHERE id=?").param(organization).query(String.class).single());
    }

    @Module(Module.NONE)
    @PutMapping("/api/platform/workspace/address")
    @Transactional
    PublicAddress rename(@RequestBody AddressInput input) {
        UUID organization = admin();
        String handle = input == null || input.handle() == null ? "" : input.handle().strip().toLowerCase(Locale.ROOT);
        if (!Handles.isValid(handle)) throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_HANDLE");
        try {
            jdbc.sql("UPDATE organization SET handle=? WHERE id=?").params(handle, organization).update();
        } catch (org.springframework.dao.DuplicateKeyException taken) {
            throw new ApiException(HttpStatus.CONFLICT, "HANDLE_TAKEN");
        }
        return publicAddress(handle);
    }

    /** The organization's own address (null without a tenant domain), read in the caller's context. */
    String addressOf(UUID organization) {
        return publicAddress(jdbc.sql("SELECT handle FROM organization WHERE id=?").param(organization).query(String.class).single()).url();
    }

    private PublicAddress publicAddress(String handle) {
        if (domain.isBlank()) return new PublicAddress(handle, null);
        return new PublicAddress(handle, scheme + "://" + handle + "." + domain + (port.isBlank() ? "" : ":" + port));
    }

    @Module(Module.NONE)
    @GetMapping("/api/platform/workspace/domain")
    Domain current() {
        return load(admin());
    }

    @Module(Module.NONE)
    @PutMapping("/api/platform/workspace/domain")
    @Transactional
    Domain replace(@RequestBody DomainInput input) {
        UUID organization = admin();
        String host = normalize(input.host());
        if (!domain.isBlank() && (host.equals(domain) || host.endsWith("." + domain))) throw invalid();
        jdbc.sql("SELECT id FROM organization WHERE id=? FOR UPDATE").param(organization).query(UUID.class).single();
        var existing = load(organization);
        if (existing.host() != null && existing.host().equals(host)) return existing;
        if ("ACTIVE".equals(existing.state())) throw new ApiException(HttpStatus.CONFLICT, "CONFLICT");
        jdbc.sql("DELETE FROM tenant_domain WHERE organization_id=?").param(organization).update();
        int inserted = jdbc.sql("INSERT INTO tenant_domain(host,organization_id) VALUES (?,?) ON CONFLICT DO NOTHING")
                .params(host, organization).update();
        if (inserted == 0) throw new ApiException(HttpStatus.CONFLICT, "CONFLICT");
        return load(organization);
    }

    @Module(Module.NONE)
    @PostMapping("/api/platform/workspace/domain/verify")
    Domain verify() {
        UUID organization = admin();
        Domain current = load(organization);
        if (current.host() == null) throw invalid();
        if ("ACTIVE".equals(current.state())) return current;
        if (!hasTxt(current.dnsName(), current.dnsValue())) throw new ApiException(HttpStatus.CONFLICT, "DOMAIN_DNS_PENDING");
        jdbc.sql("UPDATE tenant_domain SET state='VERIFIED' WHERE organization_id=? AND host=? AND challenge::text=? AND state='PENDING'")
                .params(organization, current.host(), current.dnsValue().substring(5)).update();
        Domain verified = load(organization);
        if ("VERIFIED".equals(verified.state()) && edge.confirm(organization, verified.host(), verified.dnsValue())) {
            jdbc.sql("""
                    UPDATE tenant_domain SET state='ACTIVE' WHERE organization_id=? AND host=?
                      AND challenge::text=? AND state='VERIFIED'
                    """).params(organization, verified.host(), verified.dnsValue().substring(5)).update();
            return load(organization);
        }
        return verified;
    }

    @Module(Module.NONE)
    @PostMapping("/internal/tenant/domain-activated")
    @Transactional
    void activate(@RequestBody Activation input) {
        if (!"tenant-edge".equals(TenantContextHolder.require().subject())) throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN");
        String host = normalize(input.host());
        var scope = new TenantContext("tenant-edge", "", "", "", "DOMAIN_EDGE", List.of(), false);
        var tenant = tenants.as(scope, host, () -> jdbc.sql("SELECT organization_id FROM tenant_domain WHERE host=? AND challenge=?")
                .params(host,input.challenge()).query(UUID.class).optional());
        if (tenant.isEmpty() || !edge.confirm(tenant.get(), host, "tiko=" + input.challenge())) {
            throw new ApiException(HttpStatus.CONFLICT, "CONFLICT");
        }
        int updated = tenants.as(scope, host, () -> jdbc.sql(
                "UPDATE tenant_domain SET state='ACTIVE' WHERE host=? AND challenge=? AND state IN ('VERIFIED','ACTIVE')")
                .params(host,input.challenge()).update());
        if (updated == 0) throw new ApiException(HttpStatus.CONFLICT, "CONFLICT");
    }

    @Module(Module.NONE)
    @DeleteMapping("/api/platform/workspace/domain")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove() {
        jdbc.sql("DELETE FROM tenant_domain WHERE organization_id=?").param(admin()).update();
    }

    @Module(Module.NONE)
    @GetMapping("/internal/tenant/resolve")
    @Transactional(readOnly = true)
    Address resolve(@RequestParam String host) {
        if (!"api-gateway".equals(TenantContextHolder.require().subject())) throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN");
        String normalized = normalize(host);
        var scope = new TenantContext("", "", "", "", "DOMAIN_LOOKUP", List.of(), true);
        UUID id;
        if (!domain.isBlank() && normalized.endsWith("." + domain)) {
            String label = normalized.substring(0, normalized.length() - domain.length() - 1);
            var candidate = ma.ensa.tiko.context.TenantSlug.parse(label);
            if (candidate.isPresent()) {
                id = tenants.as(scope, normalized, () -> jdbc.sql("SELECT id FROM organization WHERE id=? AND status IN ('ACTIVE','PAST_DUE')")
                        .param(candidate.get()).query(UUID.class).optional().orElse(null));
            } else if (Handles.isValid(label)) {
                // fit.tiko.ma: the lookup key is the handle, the only organization row this scope can see
                id = tenants.as(scope, label, () -> jdbc.sql("SELECT id FROM organization WHERE handle=? AND status IN ('ACTIVE','PAST_DUE')")
                        .param(label).query(UUID.class).optional().orElse(null));
            } else {
                id = null;
            }
        } else {
            id = tenants.as(scope, normalized, () -> jdbc.sql("""
                    SELECT d.organization_id FROM tenant_domain d JOIN organization o ON o.id=d.organization_id
                    WHERE d.host=? AND d.state='ACTIVE' AND o.status IN ('ACTIVE','PAST_DUE')
                    """).param(normalized).query(UUID.class).optional().orElse(null));
        }
        if (id == null) throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND");
        return new Address(id.toString(), "org-" + id);
    }

    private Domain load(UUID id) {
        return jdbc.sql("SELECT host,state,challenge FROM tenant_domain WHERE organization_id=?").param(id)
                .query((rs,row) -> new Domain(rs.getString(1), rs.getString(2), "_tiko." + rs.getString(1), "tiko=" + rs.getString(3)))
                .optional().orElse(new Domain(null, "NONE", null, null));
    }

    static String normalize(String host) {
        try {
            String value = IDN.toASCII(host.strip().replaceFirst("\\.$", ""), IDN.USE_STD3_ASCII_RULES).toLowerCase(Locale.ROOT);
            if (value.length() <= 253 && value.matches("(?:[a-z0-9-]++\\.)++[a-z][a-z0-9-]*+")) return value;
        } catch (IllegalArgumentException | NullPointerException ignored) { }
        throw invalid();
    }

    private static boolean hasTxt(String name, String expected) {
        var config = new Hashtable<String,String>();
        config.put("java.naming.factory.initial", "com.sun.jndi.dns.DnsContextFactory");
        config.put("com.sun.jndi.dns.timeout.initial", "1500");
        config.put("com.sun.jndi.dns.timeout.retries", "1");
        try {
            var dns = new InitialDirContext(config);
            try {
                var records = dns.getAttributes(name, new String[]{"TXT"}).get("TXT");
                if (records != null) for (var values = records.getAll(); values.hasMore();) {
                    if (expected.equals(values.next().toString().replace("\"", "").trim())) return true;
                }
            } finally {
                dns.close();
            }
        } catch (javax.naming.NamingException ignored) { }
        return false;
    }

    private static UUID admin() {
        var caller = TenantContextHolder.require().requireRole(TenantContext.ORG_ADMIN);
        if (!TenantContext.ORG_ADMIN.equals(caller.role())) throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN");
        return UUID.fromString(caller.organizationId());
    }

    private static ApiException invalid() { return new ApiException(HttpStatus.BAD_REQUEST, "INVALID"); }
}
