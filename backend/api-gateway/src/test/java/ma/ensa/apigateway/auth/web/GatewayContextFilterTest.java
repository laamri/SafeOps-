package ma.ensa.apigateway.auth.web;

import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import ma.ensa.apigateway.auth.AuthenticatedUser;
import ma.ensa.apigateway.auth.InvalidTokenException;
import ma.ensa.apigateway.auth.TokenAuthenticator;
import ma.ensa.apigateway.context.CallerContextResolver;
import ma.ensa.apigateway.properties.JwtProperties;
import ma.ensa.tiko.context.ContextHeaders;
import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The gateway's side of the contract: the token is verified, the context comes from the platform,
 * it is signed for this exact method and path, and nothing the client sent in X-Auth-* survives.
 */
class GatewayContextFilterTest {

    static final String KEY = "gateway-test-key-0123456789abcdef-xyz";
    static final AuthenticatedUser USER = new AuthenticatedUser("user-1", "agent", "agent@a.test", "frontend",
            Set.of(), Map.of(), 0L);
    static final TenantContext FROM_PLATFORM = new TenantContext("user-1", "agent@a.test", "org-a", "ACTIVE", "AGENT", List.of("site-a1"), false);

    final ContextSigner signer = new ContextSigner(KEY, Clock.systemUTC(), Duration.ofSeconds(30));
    final TokenAuthenticator tokens = mock(TokenAuthenticator.class);
    final AtomicReference<String> askedOrganization = new AtomicReference<>();
    boolean platformDown;
    /** The citizen's enrolment with the organization (citizen_membership, read on every request). */
    boolean enrolled = true;
    final CallerContextResolver platform = new CallerContextResolver() {
        @Override
        public TenantContext resolve(AuthenticatedUser user, String organization) {
            if (platformDown) {
                throw new CallerContextResolver.PlatformUnavailableException("down", null);
            }
            askedOrganization.set(organization);
            return FROM_PLATFORM;
        }

        @Override
        public boolean citizenMembership(TenantContext citizen, boolean enroll) {
            if (platformDown) {
                throw new CallerContextResolver.PlatformUnavailableException("down", null);
            }
            return enrolled;
        }
    };

    JwtAuthenticationFilter filter() {
        JwtProperties properties = new JwtProperties("tiko", null, Set.of(), null, null, null, null, null,
                List.of("/api/platform/signup", "/api/platform/signup/**"));
        return new JwtAuthenticationFilter(tokens, platform, signer, properties);
    }

    record Forwarded(int status, String body, HttpServletRequest downstream) {
    }

    Forwarded call(String method, String path, String token) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        if (token != null) {
            request.addHeader("Authorization", "Bearer " + token);
        }
        // a client trying to claim another organization, with every trick
        request.addHeader("X-Auth-Org-Id", "org-b");
        request.addHeader("X-Auth-Role", "ORG_ADMIN");
        request.addHeader("X-Auth-Site-Ids", "site-b1");
        request.addHeader("X-Auth-Signature", "made-up");
        request.addHeader("X-Auth-Timestamp", "1");
        request.addHeader("X-Tiko-Organization", path.startsWith("/api/citizen/") ? "d2df915e-c0b7-4d3b-904b-ee868d18ba63" : "org-a");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<HttpServletRequest> downstream = new AtomicReference<>();
        filter().doFilter(request, response, new MockFilterChain() {
            @Override
            public void doFilter(ServletRequest req, ServletResponse res) {
                downstream.set((HttpServletRequest) req);
            }
        });
        return new Forwarded(response.getStatus(), response.getContentAsString(), downstream.get());
    }

    @Test
    void aTenantHostResolvesOnlyAnExactOrganizationSlug() {
        String id = "f93bd7d9-892e-401a-a0e3-72b15aa03c62";
        assertThat(JwtAuthenticationFilter.organizationFromHost("org-" + id + ".tiko.test", "tiko.test")).isEqualTo(id);
        assertThat(JwtAuthenticationFilter.organizationFromHost("prefix.org-" + id + ".tiko.test", "tiko.test")).isEmpty();
        assertThat(JwtAuthenticationFilter.organizationFromHost("org-" + id + ".tiko.test.example", "tiko.test")).isNull();
    }

    @Test
    void theServiceReceivesTheContextFromThePlatformSignedForThisRequest() throws Exception {
        when(tokens.authenticate("good")).thenReturn(USER);
        Forwarded forwarded = call("PUT", "/api/queues/7", "good");

        HttpServletRequest downstream = forwarded.downstream();
        TenantContext seenByService = signer.verify(downstream::getHeader, "PUT", "/api/queues/7");
        assertThat(seenByService).isEqualTo(FROM_PLATFORM);
        assertThat(downstream.getHeader(ContextHeaders.ORGANIZATION)).isEqualTo("org-a");
        assertThat(askedOrganization.get()).as("the user's choice is passed to the platform, which checks it").isEqualTo("org-a");
        // the same headers are worthless on another endpoint or method
        assertThatThrownBy(() -> signer.verify(downstream::getHeader, "DELETE", "/api/queues/7")).isInstanceOf(ContextSigner.InvalidContextException.class);
        assertThatThrownBy(() -> signer.verify(downstream::getHeader, "PUT", "/api/queues/8")).isInstanceOf(ContextSigner.InvalidContextException.class);
    }

    @Test
    void aCitizenRequestSignsTheVerifiedIdentityAndScope() throws Exception {
        when(tokens.authenticate("good")).thenReturn(USER);
        Forwarded forwarded = call("GET", "/api/citizen/me", "good");
        assertThat(forwarded.status()).isEqualTo(200);
        TenantContext citizen = signer.verify(forwarded.downstream()::getHeader, "GET", "/api/citizen/me");
        assertThat(citizen.subject()).isEqualTo(USER.subject());
        assertThat(citizen.role()).isEqualTo(TenantContext.CITIZEN);
        assertThat(citizen.organizationId()).isEqualTo("d2df915e-c0b7-4d3b-904b-ee868d18ba63");
        assertThat(citizen.siteIds()).isEmpty();
        assertThat(citizen.modules()).isEmpty();
        assertThat(askedOrganization.get()).as("a citizen is never resolved as staff").isNull();
    }

    @Test
    void aCitizenWhoDidNotEnrolWithTheOrganizationIsStopped() throws Exception {
        when(tokens.authenticate("good")).thenReturn(USER);
        enrolled = false;
        Forwarded refused = call("GET", "/api/citizen/appointments", "good");
        assertThat(refused.status()).isEqualTo(403);
        assertThat(refused.body()).contains("ENROLLMENT_REQUIRED");
        assertThat(refused.downstream()).isNull();
        platformDown = true;
        Forwarded down = call("GET", "/api/citizen/appointments", "good");
        assertThat(down.status()).isEqualTo(503);
        assertThat(down.downstream()).isNull();
    }

    @Test
    void aPublicPathForwardsNoContextAtAll() throws Exception {
        Forwarded forwarded = call("POST", "/api/platform/signup", null);
        assertThat(forwarded.downstream()).isNotNull();
        assertThat(java.util.Collections.list(forwarded.downstream().getHeaderNames()))
                .noneMatch(name -> name.toLowerCase().startsWith("x-auth-"));
    }

    @Test
    void anInvalidTokenStopsTheRequestBeforeThePlatformIsAsked() throws Exception {
        when(tokens.authenticate(any())).thenThrow(new InvalidTokenException("bad"));
        Forwarded forwarded = call("GET", "/api/queues", "bad");
        assertThat(forwarded.status()).isEqualTo(401);
        assertThat(forwarded.downstream()).isNull();
        assertThat(askedOrganization.get()).isNull();
    }

    @Test
    void noTokenIsA401() throws Exception {
        when(tokens.authenticate(null)).thenThrow(new InvalidTokenException("none"));
        assertThat(call("GET", "/api/queues", null).status()).isEqualTo(401);
    }

    @Test
    void whenThePlatformCannotAnswerNothingIsForwarded() throws Exception {
        when(tokens.authenticate("good")).thenReturn(USER);
        platformDown = true;
        Forwarded forwarded = call("GET", "/api/queues", "good");
        assertThat(forwarded.status()).isEqualTo(503);
        assertThat(forwarded.body()).contains("PLATFORM_UNAVAILABLE");
        assertThat(forwarded.downstream()).isNull();
    }
}
