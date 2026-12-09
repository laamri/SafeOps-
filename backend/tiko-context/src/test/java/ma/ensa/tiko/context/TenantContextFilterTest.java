package ma.ensa.tiko.context;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class TenantContextFilterTest {

    final ContextSigner signer = new ContextSigner(ContextSignerTest.KEY, Clock.systemUTC(), Duration.ofSeconds(30));
    final TenantContextFilter filter = new TenantContextFilter(signer, List.of("/api/public/**"), List.of("/api/pay"), List.of("/internal/**"));

    record Outcome(int status, String body, TenantContext seen) {
    }

    Outcome run(String method, String path, TenantContext signedAs, String... extraHeaders) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        if (signedAs != null) {
            signer.sign(signedAs, method, path).forEach(request::addHeader);
        }
        for (int i = 0; i < extraHeaders.length; i += 2) {
            request.addHeader(extraHeaders[i], extraHeaders[i + 1]);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<TenantContext> seen = new AtomicReference<>();
        filter.doFilter(request, response, new MockFilterChain() {
            @Override
            public void doFilter(jakarta.servlet.ServletRequest req, jakarta.servlet.ServletResponse res) {
                seen.set(TenantContextHolder.current().orElse(null));
            }
        });
        assertThat(TenantContextHolder.current()).as("the context never outlives the request").isEmpty();
        return new Outcome(response.getStatus(), response.getContentAsString(), seen.get());
    }

    static TenantContext member(String status, boolean readOnly) {
        return new TenantContext("u1", "u1@example.com", "org-a", status, "ORG_ADMIN", List.of("s1"), readOnly);
    }

    @Test
    void forgedHeadersWithoutSignatureAreRefused() throws Exception {
        Outcome outcome = run("GET", "/api/queues", null,
                ContextHeaders.SUBJECT, "attacker", ContextHeaders.ORGANIZATION, "org-b", ContextHeaders.ROLE, "ORG_ADMIN");
        assertThat(outcome.status()).isEqualTo(401);
        assertThat(outcome.body()).contains("UNAUTHENTICATED");
        assertThat(outcome.seen()).isNull();
    }

    @Test
    void aSignedCallerReachesTheService() throws Exception {
        Outcome outcome = run("GET", "/api/queues", member("ACTIVE", false));
        assertThat(outcome.status()).isEqualTo(200);
        assertThat(outcome.seen().organizationId()).isEqualTo("org-a");
    }

    @Test
    void publicPathsHaveNoCallerEvenWithHeaders() throws Exception {
        Outcome outcome = run("GET", "/api/public/plans", null, ContextHeaders.SUBJECT, "attacker", ContextHeaders.ORGANIZATION, "org-b");
        assertThat(outcome.status()).isEqualTo(200);
        assertThat(outcome.seen()).isNull();
    }

    @Test
    void anOrganizationThatIsNotUsableCannotWriteButCanRead() throws Exception {
        assertThat(run("POST", "/api/queues", member("SUSPENDED", false)).body()).contains("ORG_SUSPENDED");
        assertThat(run("PUT", "/api/queues/1", member("PENDING_PAYMENT", false)).body()).contains("ORG_NOT_ACTIVE");
        assertThat(run("GET", "/api/queues", member("SUSPENDED", false)).status()).isEqualTo(200);
        assertThat(run("POST", "/api/queues", member("PAST_DUE", false)).status()).isEqualTo(200);
        assertThat(run("POST", "/api/pay", member("SUSPENDED", false)).status()).as("exempt path").isEqualTo(200);
    }

    @Test
    void aReadOnlyMemberCannotWrite() throws Exception {
        assertThat(run("DELETE", "/api/queues/1", member("ACTIVE", true)).body()).contains("READ_ONLY");
        assertThat(run("GET", "/api/queues", member("ACTIVE", true)).status()).isEqualTo(200);
    }

    @Test
    void servicePathsAreForServicesOnlyAndServicesStayThere() throws Exception {
        assertThat(run("GET", "/internal/context", member("ACTIVE", false)).status()).isEqualTo(403);
        assertThat(run("GET", "/internal/context", TenantContext.service("api-gateway")).status()).isEqualTo(200);
        assertThat(run("GET", "/api/queues", TenantContext.service("api-gateway")).status()).isEqualTo(403);
    }
}
