package ma.ensa.platformservice.identity;

import ma.ensa.platformservice.config.PlatformProperties;
import ma.ensa.platformservice.web.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.net.URI;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Keycloak admin API, called with the service account of the dedicated "tiko-platform" client
 * (realm-management: manage-users and view-users only). Accounts only: no role, no group.
 */
@Component
public class KeycloakIdentityProvider implements IdentityProvider {

    private static final Logger log = LoggerFactory.getLogger(KeycloakIdentityProvider.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String PASSWORD_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789";

    private final PlatformProperties.Keycloak keycloak;
    // created on first use: no socket is opened while the service starts
    private volatile RestClient client;
    private final AtomicReference<CachedToken> cachedToken = new AtomicReference<>();

    public KeycloakIdentityProvider(PlatformProperties properties) {
        this.keycloak = properties.keycloak();
    }

    @Override
    public String createUser(String email, String displayName, String password) {
        return create(email, displayName, Map.of("type", "password", "value", password, "temporary", false), List.of());
    }

    @Override
    public Invitation inviteUser(String email, String displayName) {
        String temporary = temporaryPassword();
        String subject = create(email, displayName, Map.of("type", "password", "value", temporary, "temporary", true),
                List.of("UPDATE_PASSWORD"));
        return new Invitation(subject, temporary);
    }

    /** "Salma El Amrani" -> {"Salma", "El Amrani"}; a single word is used for both. */
    static String[] names(String displayName) {
        String clean = displayName == null ? "" : displayName.trim().replaceAll("\\s+", " ");
        int space = clean.indexOf(' ');
        return space < 0 ? new String[]{clean, clean} : new String[]{clean.substring(0, space), clean.substring(space + 1)};
    }

    private String create(String email, String displayName, Map<String, Object> credential, List<String> requiredActions) {
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("username", email);
        user.put("email", email);
        // Keycloak's default user profile requires both names: without the last name, the first
        // sign-in stops on an "Update Account Information" form
        String[] names = names(displayName);
        user.put("firstName", names[0]);
        user.put("lastName", names[1]);
        user.put("enabled", true);
        user.put("emailVerified", false);
        user.put("credentials", List.of(credential));
        user.put("requiredActions", requiredActions);
        try {
            ResponseEntity<Void> created = http().post().uri(adminUri("/users"))
                    .header(HttpHeaders.AUTHORIZATION, bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(user)
                    .retrieve()
                    .toBodilessEntity();
            URI location = created.getHeaders().getLocation();
            if (location == null) {
                throw new ApiException(HttpStatus.BAD_GATEWAY, "IDENTITY_UNAVAILABLE", "keycloak returned no user location");
            }
            String path = location.getPath();
            return path.substring(path.lastIndexOf('/') + 1);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 409) {
                throw new ApiException(HttpStatus.CONFLICT, "EMAIL_TAKEN");
            }
            if (e.getStatusCode().value() == 400) {
                // the realm's password policy refused the password
                throw new ApiException(HttpStatus.BAD_REQUEST, "WEAK_PASSWORD");
            }
            throw unavailable(e);
        } catch (RestClientException e) {
            throw unavailable(e);
        }
    }

    @Override
    public void markEmailVerified(String subject) {
        update(subject, Map.of("emailVerified", true));
    }

    @Override
    public void setEnabled(String subject, boolean enabled) {
        update(subject, Map.of("enabled", enabled));
    }

    private void update(String subject, Map<String, Object> changes) {
        try {
            http().put().uri(adminUri("/users/" + subject))
                    .header(HttpHeaders.AUTHORIZATION, bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(changes)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientException e) {
            throw unavailable(e);
        }
    }

    @Override
    public void deleteUserQuietly(String subject) {
        try {
            http().delete().uri(adminUri("/users/" + subject)).header(HttpHeaders.AUTHORIZATION, bearer()).retrieve().toBodilessEntity();
        } catch (RuntimeException e) {
            log.warn("could not delete keycloak user {} after a failed signup: {}", subject, e.getMessage());
        }
    }

    RestClient http() {
        RestClient current = client;
        if (current == null) {
            synchronized (this) {
                if (client == null) {
                    client = RestClient.create();
                }
                current = client;
            }
        }
        return current;
    }

    String bearer() {
        CachedToken current = cachedToken.get();
        if (current != null && Instant.now().isBefore(current.expiresAt())) {
            return "Bearer " + current.value();
        }
        if (keycloak.clientSecret() == null || keycloak.clientSecret().isBlank()) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "IDENTITY_UNAVAILABLE", "platform keycloak client is not configured");
        }
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("client_id", keycloak.clientId());
        form.add("client_secret", keycloak.clientSecret());
        try {
            Map<String, Object> response = http().post()
                    .uri(keycloak.baseUrl() + "/realms/" + keycloak.realm() + "/protocol/openid-connect/token")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(new ParameterizedTypeReference<Map<String, Object>>() {
                    });
            if (response == null || response.get("access_token") == null) {
                throw new ApiException(HttpStatus.BAD_GATEWAY, "IDENTITY_UNAVAILABLE", "no admin token");
            }
            long lifetime = ((Number) response.getOrDefault("expires_in", 30)).longValue();
            CachedToken refreshed = new CachedToken(String.valueOf(response.get("access_token")),
                    Instant.now().plusSeconds(Math.max(5, lifetime - 15)));
            cachedToken.set(refreshed);
            return "Bearer " + refreshed.value();
        } catch (RestClientException e) {
            throw unavailable(e);
        }
    }

    String adminUri(String path) {
        return keycloak.baseUrl() + "/admin/realms/" + keycloak.realm() + path;
    }

    private static ApiException unavailable(Exception e) {
        log.warn("keycloak admin call failed: {}", e.getMessage());
        return new ApiException(HttpStatus.BAD_GATEWAY, "IDENTITY_UNAVAILABLE", "keycloak admin call failed");
    }

    private static String temporaryPassword() {
        StringBuilder password = new StringBuilder(24);
        for (int i = 0; i < 20; i++) {
            password.append(PASSWORD_ALPHABET.charAt(RANDOM.nextInt(PASSWORD_ALPHABET.length())));
        }
        return password.append("aZ7!").toString();
    }

    private record CachedToken(String value, Instant expiresAt) {
    }
}
