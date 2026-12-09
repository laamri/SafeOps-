package ma.ensa.platformservice;

import ma.ensa.platformservice.identity.IdentityProvider;
import ma.ensa.platformservice.web.ApiException;
import org.springframework.http.HttpStatus;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** In-memory accounts instead of Keycloak. Remembers what was created, verified and deleted. */
public class TestIdentityProvider implements IdentityProvider {

    public final Map<String, String> subjectsByEmail = new ConcurrentHashMap<>();
    public final Set<String> verified = ConcurrentHashMap.newKeySet();
    public final Set<String> deleted = ConcurrentHashMap.newKeySet();
    public final Set<String> disabled = ConcurrentHashMap.newKeySet();

    @Override
    public String createUser(String email, String displayName, String password) {
        if (subjectsByEmail.containsKey(email)) {
            throw new ApiException(HttpStatus.CONFLICT, "EMAIL_TAKEN");
        }
        String subject = UUID.randomUUID().toString();
        subjectsByEmail.put(email, subject);
        return subject;
    }

    @Override
    public Invitation inviteUser(String email, String displayName) {
        return new Invitation(createUser(email, displayName, "temporary"), "Temporary-Password-1");
    }

    @Override
    public void markEmailVerified(String subject) {
        verified.add(subject);
    }

    @Override
    public void setEnabled(String subject, boolean enabled) {
        if (enabled) {
            disabled.remove(subject);
        } else {
            disabled.add(subject);
        }
    }

    @Override
    public void deleteUserQuietly(String subject) {
        deleted.add(subject);
        subjectsByEmail.values().remove(subject);
    }
}
