package ma.ensa.platformservice.identity;

/**
 * The user accounts (one Keycloak realm). Roles and organizations are NOT stored there: they live
 * in the platform database (membership). Implemented by {@link KeycloakIdentityProvider}.
 */
public interface IdentityProvider {

    /**
     * Creates an enabled account whose e-mail is not verified yet.
     *
     * @return the account's subject (the "sub" claim of its tokens)
     * @throws ma.ensa.platformservice.web.ApiException EMAIL_TAKEN (409) when the e-mail exists,
     *                                                  WEAK_PASSWORD (400) when the realm refuses it
     */
    String createUser(String email, String displayName, String password);

    /** Creates an account with a temporary password the user must change at first login. */
    Invitation inviteUser(String email, String displayName);

    void markEmailVerified(String subject);

    void setEnabled(String subject, boolean enabled);

    /** Best effort, used to undo a signup that failed after the account was created. */
    void deleteUserQuietly(String subject);

    record Invitation(String subject, String temporaryPassword) {
    }
}
