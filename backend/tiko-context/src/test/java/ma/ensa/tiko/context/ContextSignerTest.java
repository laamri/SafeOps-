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

class ContextSignerTest {

    static final String KEY = "a-test-key-that-is-long-enough-1234567890";
    static final Instant NOW = Instant.parse("2026-11-21T10:00:00Z");
    static final TenantContext AGENT = new TenantContext("user-1", "agent@example.com", "org-a", "ACTIVE", "AGENT", List.of("site-1"), false);

    final ContextSigner signer = new ContextSigner(KEY, Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofSeconds(30));

    @Test
    void aSignedContextIsReadBackIntact() {
        Map<String, String> headers = signer.sign(AGENT, "GET", "/api/queues");
        assertThat(signer.verify(headers::get, "GET", "/api/queues")).isEqualTo(AGENT);
    }

    @Test
    void unsignedOrForgedHeadersAreRefused() {
        Map<String, String> forged = new HashMap<>();
        forged.put(ContextHeaders.SUBJECT, "attacker");
        forged.put(ContextHeaders.ORGANIZATION, "org-b");
        forged.put(ContextHeaders.ROLE, "ORG_ADMIN");
        assertThatThrownBy(() -> signer.verify(forged::get, "GET", "/api/queues")).isInstanceOf(ContextSigner.InvalidContextException.class);

        forged.put(ContextHeaders.TIMESTAMP, Long.toString(NOW.toEpochMilli()));
        forged.put(ContextHeaders.SIGNATURE, "made-up");
        assertThatThrownBy(() -> signer.verify(forged::get, "GET", "/api/queues")).isInstanceOf(ContextSigner.InvalidContextException.class);
    }

    @Test
    void changingAnyValueBreaksTheSignature() {
        for (String header : List.of(ContextHeaders.SUBJECT, ContextHeaders.ORGANIZATION, ContextHeaders.ORGANIZATION_STATUS,
                ContextHeaders.ROLE, ContextHeaders.SITES, ContextHeaders.READ_ONLY, ContextHeaders.EMAIL)) {
            Map<String, String> headers = new HashMap<>(signer.sign(AGENT, "GET", "/api/queues"));
            headers.put(header, headers.get(header) + "x");
            assertThatThrownBy(() -> signer.verify(headers::get, "GET", "/api/queues"))
                    .as(header).isInstanceOf(ContextSigner.InvalidContextException.class);
        }
    }

    @Test
    void aSignatureIsBoundToItsMethodAndPath() {
        Map<String, String> headers = signer.sign(AGENT, "GET", "/api/queues");
        assertThatThrownBy(() -> signer.verify(headers::get, "DELETE", "/api/queues")).isInstanceOf(ContextSigner.InvalidContextException.class);
        assertThatThrownBy(() -> signer.verify(headers::get, "GET", "/api/queues/7")).isInstanceOf(ContextSigner.InvalidContextException.class);
    }

    @Test
    void anOldSignatureIsRefused() {
        Map<String, String> headers = signer.sign(AGENT, "GET", "/api/queues");
        ContextSigner later = new ContextSigner(KEY, Clock.fixed(NOW.plusSeconds(31), ZoneOffset.UTC), Duration.ofSeconds(30));
        assertThatThrownBy(() -> later.verify(headers::get, "GET", "/api/queues")).isInstanceOf(ContextSigner.InvalidContextException.class);
    }

    @Test
    void anotherKeyIsRefused() {
        Map<String, String> headers = new ContextSigner("another-key-that-is-also-long-enough-0987", Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofSeconds(30))
                .sign(AGENT, "GET", "/api/queues");
        assertThatThrownBy(() -> signer.verify(headers::get, "GET", "/api/queues")).isInstanceOf(ContextSigner.InvalidContextException.class);
    }

    @Test
    void aShortKeyIsRejectedAtStartup() {
        assertThatThrownBy(() -> new ContextSigner("short", Clock.systemUTC(), Duration.ofSeconds(30))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ContextSigner("", Clock.systemUTC(), Duration.ofSeconds(30))).isInstanceOf(IllegalArgumentException.class);
    }
}
