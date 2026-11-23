package ma.ensa.apigateway.auth.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import ma.ensa.apigateway.auth.AuthenticatedUser;
import ma.ensa.apigateway.auth.InvalidTokenException;
import ma.ensa.apigateway.auth.TokenAuthenticator;
import ma.ensa.apigateway.context.CallerContextResolver;
import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.apigateway.properties.JwtProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.server.PathContainer;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * The gate. Every request either carries a token this gateway can verify, or matches one of
 * provider.jwt.public-paths, or gets a 401 - and nothing reaches a downstream service
 * before that decision is made.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    /**
     * Where the verified caller is published for the rest of this request.
     */
    public static final String PRINCIPAL = AuthenticatedUser.class.getName();

    /** The caller context signed for this request. */
    public static final String CONTEXT = TenantContext.class.getName();

    private static final String BEARER = "Bearer ";

    private static final Logger log = LoggerFactory.getLogger(JwtAuthenticationFilter.class);

    /** The organization a user who belongs to several picks for this request. */
    public static final String ORGANIZATION_CHOICE = "X-Tiko-Organization";

    private final TokenAuthenticator authenticator;
    private final CallerContextResolver contexts;
    private final ContextSigner signer;
    private final List<PathPattern> publicPaths;
    private final ClientAddress clients;

    /** Private networks and loopback: the web front's nginx or an ingress in front of this gateway. */
    static final String DEFAULT_TRUSTED_PROXIES = "10.0.0.0/8,172.16.0.0/12,192.168.0.0/16,127.0.0.1/32,::1/128";

    public JwtAuthenticationFilter(TokenAuthenticator authenticator, CallerContextResolver contexts, ContextSigner signer,
                                   JwtProperties properties) {
        this(authenticator, contexts, signer, properties, List.of(DEFAULT_TRUSTED_PROXIES.split(",")));
    }

    @org.springframework.beans.factory.annotation.Autowired
    public JwtAuthenticationFilter(TokenAuthenticator authenticator, CallerContextResolver contexts, ContextSigner signer,
                                   JwtProperties properties,
                                   @org.springframework.beans.factory.annotation.Value("${gateway.trusted-proxies:" + DEFAULT_TRUSTED_PROXIES + "}") List<String> trustedProxies) {
        this.clients = new ClientAddress(trustedProxies);
        this.authenticator = authenticator;
        this.contexts = contexts;
        this.signer = signer;
        PathPatternParser parser = new PathPatternParser();
        this.publicPaths = properties.publicPaths().stream().map(parser::parse).toList();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {

        if (isPublic(request)) {
            // still wrapped: a public path must not be a way to smuggle in X-Auth-* headers. The only
            // one added is the client's IP as this gateway sees it (rate limits of the public pages)
            chain.doFilter(new AuthenticatedRequest(request, Map.of(ma.ensa.tiko.context.ContextHeaders.CLIENT_IP, clients.of(request))), response);
            return;
        }

        String token = bearerToken(request);
        AuthenticatedUser user;
        try {
            user = authenticator.authenticate(token);
        } catch (InvalidTokenException e) {
            // the reason stays in the log; the caller is told no more than "invalid_token"
            log.debug("rejected {} {}: {}", request.getMethod(), request.getRequestURI(), e.getMessage());
            unauthorized(response, token == null ? null : "invalid_token");
            return;
        }
        request.setAttribute(PRINCIPAL, user);

        TenantContext context;
        try {
            // organization, status, role and sites come from the platform database, on every request
            context = contexts.resolve(user, request.getHeader(ORGANIZATION_CHOICE), request.getMethod(),
                    request.getRequestURI() + (request.getQueryString() == null ? "" : "?" + request.getQueryString()));
        } catch (CallerContextResolver.PlatformUnavailableException e) {
            log.warn("caller context unavailable: {}", e.getMessage());
            refuse(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "PLATFORM_UNAVAILABLE");
            return;
        }
        request.setAttribute(CONTEXT, context);
        // signed for this method and path: the downstream service checks both
        Map<String, String> signed = signer.sign(context, request.getMethod(), pathWithinApplication(request));
        chain.doFilter(new AuthenticatedRequest(request, signed), response);
    }

    private static void refuse(HttpServletResponse response, int status, String code) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"code\":\"" + code + "\",\"status\":" + status + "}");
    }

    private boolean isPublic(HttpServletRequest request) {
        PathContainer path = PathContainer.parsePath(pathWithinApplication(request));
        return publicPaths.stream().anyMatch(pattern -> pattern.matches(path));
    }

    private String pathWithinApplication(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String context = request.getContextPath();
        if (context != null && !context.isEmpty() && uri.startsWith(context)) {
            uri = uri.substring(context.length());
        }
        return uri.isEmpty() ? "/" : uri;
    }

    private String bearerToken(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
            return null;
        }
        String token = header.substring(BEARER.length()).trim();
        return token.isEmpty() ? null : token;
    }

    /**
     * RFC 6750: a missing token is answered with a bare challenge, a bad one with error=invalid_token.
     */
    private void unauthorized(HttpServletResponse response, String error) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE,
                error == null ? "Bearer" : "Bearer error=\"" + error + "\"");
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"error\":\"" + (error == null ? "unauthorized" : error)
                + "\",\"error_description\":\"a valid bearer token is required\"}");
    }
}
