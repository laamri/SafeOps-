package ma.ensa.platformservice.identity;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Keycloak's user profile requires a first AND a last name, or the first sign-in asks for them. */
class KeycloakNamesTest {

    @Test
    void theDisplayNameGivesBothNames() {
        assertThat(KeycloakIdentityProvider.names("Salma El Amrani")).containsExactly("Salma", "El Amrani");
        assertThat(KeycloakIdentityProvider.names("  Karim   Agent ")).containsExactly("Karim", "Agent");
        assertThat(KeycloakIdentityProvider.names("karim")).containsExactly("karim", "karim");
    }
}
