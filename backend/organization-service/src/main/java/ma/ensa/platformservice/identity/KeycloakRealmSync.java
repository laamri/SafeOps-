package ma.ensa.platformservice.identity;

import ma.ensa.platformservice.billing.Platform;
import ma.ensa.platformservice.config.PlatformProperties;
import ma.ensa.tiko.context.TenantDatabase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClientResponseException;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Keeps the realm in step with PostgreSQL, which stays the only source of truth:
 * <ul>
 *   <li><b>domains</b>: the "frontend" client accepts the sign-in return, the CORS origin and the
 *   sign-out return of every live organization address ({@code <handle>.<tenant domain>} and its
 *   active custom domain), besides the portal origins;</li>
 *   <li><b>roles</b>: a read-only mirror of the memberships, as groups
 *   {@code tenants/<handle>/{ORG_ADMIN,MANAGER,AGENT,CITIZEN}} (attribute organization = the id).</li>
 * </ul>
 * Authorization never reads the mirror: the gateway and the services keep checking the database.
 * The job polls every few seconds and calls Keycloak only when the wanted state changed (or every
 * ten minutes, to repair a change made by hand in the console).
 */
@Component
class KeycloakRealmSync {

    private static final Logger log = LoggerFactory.getLogger(KeycloakRealmSync.class);
    static final List<String> ROLES = List.of("ORG_ADMIN", "MANAGER", "AGENT", "CITIZEN");
    private static final String ROOT = "tenants";
    private static final Duration REPAIR = Duration.ofMinutes(10);

    private final KeycloakIdentityProvider keycloak;
    private final PlatformProperties.Keycloak settings;
    private final JdbcClient jdbc;
    private final TenantDatabase tenants;
    private final TransactionTemplate tx;
    private final boolean enabled;
    private final String domain;
    private final String scheme;
    private final String port;
    private final List<String> portalOrigins;
    private volatile String applied;
    private volatile Instant appliedAt = Instant.EPOCH;

    KeycloakRealmSync(KeycloakIdentityProvider keycloak, PlatformProperties properties, JdbcClient jdbc, TenantDatabase tenants,
                      TransactionTemplate tx,
                      @Value("${tiko.keycloak.sync-enabled:true}") boolean enabled,
                      @Value("${tiko.tenant.domain:}") String domain,
                      @Value("${tiko.tenant.scheme:https}") String scheme,
                      @Value("${tiko.tenant.port:}") String port,
                      @Value("${tiko.frontend.origins:}") String portalOrigins) {
        this.keycloak = keycloak;
        this.settings = properties.keycloak();
        this.jdbc = jdbc;
        this.tenants = tenants;
        this.tx = tx;
        this.enabled = enabled;
        this.domain = domain.strip().toLowerCase(Locale.ROOT);
        this.scheme = scheme.strip();
        this.port = port.strip();
        this.portalOrigins = Arrays.stream(portalOrigins.split(",")).map(String::strip).filter(s -> !s.isEmpty()).toList();
    }

    record Organization(UUID id, String handle, boolean live) {}
    record Member(UUID organization, String role, String subject) {}
    record Wanted(List<String> origins, List<Organization> organizations, Map<UUID, Map<String, Set<String>>> members) {}

    @Scheduled(initialDelayString = "${tiko.keycloak.sync-initial-ms:20000}", fixedDelayString = "${tiko.keycloak.sync-ms:10000}")
    void run() {
        if (!enabled || settings.clientSecret() == null || settings.clientSecret().isBlank()) return;
        try {
            sync();
        } catch (RuntimeException e) {
            log.warn("keycloak realm sync failed, retried on the next run: {}", e.getMessage());
        }
    }

    void sync() {
        Wanted wanted = read();
        // checked on every run (one read, written only when it differs): re-running keycloak-init
        // resets the client's addresses, and the organizations' sign-in must not wait for the repair
        syncClient(wanted.origins());
        String fingerprint = fingerprint(wanted);
        if (fingerprint.equals(applied) && Instant.now().isBefore(appliedAt.plus(REPAIR))) return;
        syncGroups(wanted);
        applied = fingerprint;
        appliedAt = Instant.now();
        log.info("keycloak realm in step: {} origins, {} organizations", wanted.origins().size(), wanted.organizations().size());
    }

    // ------------------------------------------------------------------ desired state, from PostgreSQL

    Wanted read() {
        return tx.execute(status -> tenants.as(Platform.CONTEXT, "", () -> {
            List<Organization> organizations = jdbc.sql("SELECT id, handle, status IN ('ACTIVE','PAST_DUE') FROM organization ORDER BY id")
                    .query((rs, row) -> new Organization(rs.getObject(1, UUID.class), rs.getString(2), rs.getBoolean(3))).list();
            List<Member> members = new ArrayList<>(jdbc.sql("SELECT organization_id, role, user_subject FROM membership WHERE active")
                    .query((rs, row) -> new Member(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3))).list());
            members.addAll(jdbc.sql("SELECT organization_id, 'CITIZEN', subject FROM citizen_membership")
                    .query((rs, row) -> new Member(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3))).list());
            List<String> customHosts = jdbc.sql("""
                    SELECT d.host FROM tenant_domain d JOIN organization o ON o.id = d.organization_id
                    WHERE d.state = 'ACTIVE' AND o.status IN ('ACTIVE','PAST_DUE') ORDER BY d.host""").query(String.class).list();

            TreeSet<String> origins = new TreeSet<>(portalOrigins);
            if (!domain.isBlank()) {
                organizations.stream().filter(Organization::live)
                        .forEach(o -> origins.add(scheme + "://" + o.handle() + "." + domain + (port.isBlank() ? "" : ":" + port)));
            }
            customHosts.forEach(host -> origins.add("https://" + host));

            Map<UUID, Map<String, Set<String>>> byOrganization = new TreeMap<>();
            for (Organization o : organizations) {
                Map<String, Set<String>> roles = new TreeMap<>();
                ROLES.forEach(role -> roles.put(role, new TreeSet<>()));
                byOrganization.put(o.id(), roles);
            }
            for (Member m : members) {
                var roles = byOrganization.get(m.organization());
                if (roles != null && roles.containsKey(m.role())) roles.get(m.role()).add(m.subject());
            }
            return new Wanted(List.copyOf(origins), organizations, byOrganization);
        }));
    }

    private static String fingerprint(Wanted wanted) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest((wanted.origins() + "|" + wanted.organizations() + "|"
                    + wanted.members()).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ domains: the frontend client

    private void syncClient(List<String> origins) {
        List<Map<String, Object>> found = get("/clients?clientId=frontend");
        if (found.isEmpty()) {
            log.warn("keycloak client 'frontend' not found, domains not synced");
            return;
        }
        Map<String, Object> client = new LinkedHashMap<>(found.getFirst());
        List<String> redirects = origins.stream().map(o -> o + "/auth/return").toList();
        @SuppressWarnings("unchecked")
        Map<String, Object> attributes = new LinkedHashMap<>((Map<String, Object>) client.getOrDefault("attributes", Map.of()));
        // the home page, and /auth/return to sign in with another account right after signing out
        String logout = origins.stream().flatMap(o -> java.util.stream.Stream.of(o + "/", o + "/auth/return")).collect(Collectors.joining("##"));
        if (new TreeSet<>(asStrings(client.get("redirectUris"))).equals(new TreeSet<>(redirects))
                && new TreeSet<>(asStrings(client.get("webOrigins"))).equals(new TreeSet<>(origins))
                && logout.equals(attributes.get("post.logout.redirect.uris"))) return;
        client.put("redirectUris", redirects);
        client.put("webOrigins", origins);
        attributes.put("post.logout.redirect.uris", logout);
        client.put("attributes", attributes);
        put("/clients/" + client.get("id"), client);
    }

    // ------------------------------------------------------------------ roles: the group mirror

    private void syncGroups(Wanted wanted) {
        String root = ensureTopGroup();
        Map<String, Map<String, Object>> byOrganization = new HashMap<>();
        for (Map<String, Object> child : children(root)) {
            String organization = attribute(child, "organization");
            if (organization != null) byOrganization.put(organization, child);
        }
        for (Organization o : wanted.organizations()) {
            Map<String, Object> group = byOrganization.remove(o.id().toString());
            String groupId;
            Map<String, Object> representation = new LinkedHashMap<>();
            representation.put("name", o.handle());
            representation.put("attributes", Map.of("organization", List.of(o.id().toString())));
            if (group == null) {
                groupId = create("/groups/" + root + "/children", representation);
            } else {
                groupId = String.valueOf(group.get("id"));
                if (!o.handle().equals(group.get("name"))) {
                    representation.put("id", groupId);
                    put("/groups/" + groupId, representation);
                }
            }
            Map<String, String> roleGroups = new HashMap<>();
            for (Map<String, Object> child : children(groupId)) roleGroups.put(String.valueOf(child.get("name")), String.valueOf(child.get("id")));
            for (String role : ROLES) {
                String roleGroup = roleGroups.get(role);
                if (roleGroup == null) roleGroup = create("/groups/" + groupId + "/children", Map.of("name", role));
                syncMembers(roleGroup, wanted.members().get(o.id()).get(role));
            }
        }
        // organizations removed from the database (purged): their mirror goes too
        for (Map<String, Object> stale : byOrganization.values()) delete("/groups/" + stale.get("id"));
    }

    private void syncMembers(String group, Set<String> wanted) {
        Set<String> present = get("/groups/" + group + "/members?first=0&max=100000&briefRepresentation=true").stream()
                .map(user -> String.valueOf(user.get("id"))).collect(Collectors.toSet());
        for (String subject : wanted) {
            if (present.contains(subject)) continue;
            try {
                put("/users/" + subject + "/groups/" + group, null);
            } catch (RestClientResponseException e) {
                // a membership whose account no longer exists in Keycloak: nothing to mirror
                if (e.getStatusCode().value() != 404) throw e;
            }
        }
        for (String subject : present) {
            if (!wanted.contains(subject)) delete("/users/" + subject + "/groups/" + group);
        }
    }

    private String ensureTopGroup() {
        for (Map<String, Object> group : get("/groups?search=" + ROOT + "&exact=true&briefRepresentation=true")) {
            if (ROOT.equals(group.get("name"))) return String.valueOf(group.get("id"));
        }
        return create("/groups", Map.of("name", ROOT, "attributes", Map.of("managed-by", List.of("tiko-platform"))));
    }

    private List<Map<String, Object>> children(String group) {
        return get("/groups/" + group + "/children?first=0&max=100000&briefRepresentation=false");
    }

    // ------------------------------------------------------------------ admin API

    private List<Map<String, Object>> get(String path) {
        List<Map<String, Object>> body = keycloak.http().get().uri(URI.create(keycloak.adminUri(path)))
                .header(HttpHeaders.AUTHORIZATION, keycloak.bearer())
                .retrieve().body(new ParameterizedTypeReference<List<Map<String, Object>>>() { });
        return body == null ? List.of() : body;
    }

    private String create(String path, Object body) {
        URI location = keycloak.http().post().uri(URI.create(keycloak.adminUri(path)))
                .header(HttpHeaders.AUTHORIZATION, keycloak.bearer())
                .contentType(MediaType.APPLICATION_JSON).body(body)
                .retrieve().toBodilessEntity().getHeaders().getLocation();
        if (location == null) throw new IllegalStateException("keycloak returned no location for " + path);
        String value = location.getPath();
        return value.substring(value.lastIndexOf('/') + 1);
    }

    private void put(String path, Object body) {
        var request = keycloak.http().put().uri(URI.create(keycloak.adminUri(path)))
                .header(HttpHeaders.AUTHORIZATION, keycloak.bearer());
        if (body != null) request = request.contentType(MediaType.APPLICATION_JSON).body(body);
        request.retrieve().toBodilessEntity();
    }

    private void delete(String path) {
        try {
            keycloak.http().delete().uri(URI.create(keycloak.adminUri(path)))
                    .header(HttpHeaders.AUTHORIZATION, keycloak.bearer()).retrieve().toBodilessEntity();
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() != 404) throw e;
        }
    }

    private static List<String> asStrings(Object value) {
        if (!(value instanceof Collection<?> values)) return List.of();
        return values.stream().map(String::valueOf).toList();
    }

    private static String attribute(Map<String, Object> group, String name) {
        if (!(group.get("attributes") instanceof Map<?, ?> attributes)) return null;
        Object values = attributes.get(name);
        return values instanceof List<?> list && !list.isEmpty() ? String.valueOf(list.getFirst()) : null;
    }
}
