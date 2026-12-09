package ma.ensa.tiko.context;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Step 2C.2: the plan's modules travel in the signed context; the shared check refuses with MODULE_LOCKED. */
class ModuleTest {

    static final ContextSigner SIGNER = new ContextSigner("module-test-key-0123456789abcdefghijklmn",
            Clock.fixed(Instant.parse("2026-11-22T10:00:00Z"), ZoneOffset.UTC), Duration.ofSeconds(30));

    static final TenantContext PRO = new TenantContext("u", "", "org", "ACTIVE", "ORG_ADMIN", List.of("s1"), false,
            List.of("TICKET_TRANSFER", "EXPORT"));

    @Test
    void theModulesAreSignedAndReadBack() {
        Map<String, String> headers = new HashMap<>(SIGNER.sign(PRO, "POST", "/api/x"));
        assertThat(SIGNER.verify(headers::get, "POST", "/api/x").modules()).containsExactly("EXPORT", "TICKET_TRANSFER");
        // adding a module the plan does not have breaks the signature
        headers.put(ContextHeaders.MODULES, "EXPORT,TICKET_TRANSFER,AUDIT");
        assertThatThrownBy(() -> SIGNER.verify(headers::get, "POST", "/api/x")).isInstanceOf(ContextSigner.InvalidContextException.class);
    }

    @Test
    void theSharedCheckRefusesAMissingModule() {
        assertThat(PRO.requireModule("EXPORT")).isSameAs(PRO);
        assertThatThrownBy(() -> PRO.requireModule("AUDIT")).isInstanceOf(TenantAccessException.class)
                .satisfies(e -> assertThat(((TenantAccessException) e).code()).isEqualTo("MODULE_LOCKED"))
                .satisfies(e -> assertThat(((TenantAccessException) e).status()).isEqualTo(403));
        TenantContext essentiel = new TenantContext("u", "", "org", "ACTIVE", "ORG_ADMIN", List.of("s1"), false);
        assertThatThrownBy(() -> essentiel.requireModule("EXPORT")).isInstanceOf(TenantAccessException.class);
        // a backend service is not an organization's caller
        assertThat(TenantContext.service("platform-service").requireModule("EXPORT")).isNotNull();
    }
}
