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
    final CallerContextResolver platform = (user, organization) -> {
        if (platformDown) {
            throw new CallerContextResolver.PlatformUnavailableException("down", null);
        }
        askedOrganization.set(organization);
        return FROM_PLATFORM;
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
        request.addHeader("X-Tiko-Organization", "org-a");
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
    void aPublicPathForwardsNoContextAtAll() throws Exception {
        Forwarded forwarded = call("POST", "/api/platform/signup", null);
        assertThat(forwarded.downstream()).isNotNull();
        // no caller context: the only X-Auth-* header is the client's IP as the gateway saw it (rate limits)
        assertThat(java.util.Collections.list(forwarded.downstream().getHeaderNames()))
                .filteredOn(name -> name.toLowerCase().startsWith("x-auth-"))
                .containsExactly(ma.ensa.tiko.context.ContextHeaders.CLIENT_IP);
        assertThat(forwarded.downstream().getHeader("X-Auth-Subject")).isNull();
    }

    @Test
    void aClientCannotChooseTheIpThePublicPagesAreLimitedBy() throws Exception {
        org.springframework.mock.web.MockHttpServletRequest request = new org.springframework.mock.web.MockHttpServletRequest("POST", "/api/platform/signup");
        request.setRemoteAddr("203.0.113.9");
        request.addHeader("X-Auth-Client-Ip", "1.1.1.1");
        request.addHeader("X-Forwarded-For", "2.2.2.2");
        java.util.concurrent.atomic.AtomicReference<jakarta.servlet.http.HttpServletRequest> seen = new java.util.concurrent.atomic.AtomicReference<>();
        filter().doFilter(request, new org.springframework.mock.web.MockHttpServletResponse(), (req, res) -> seen.set((jakarta.servlet.http.HttpServletRequest) req));
        assertThat(seen.get().getHeader("X-Auth-Client-Ip")).isEqualTo("203.0.113.9");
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
