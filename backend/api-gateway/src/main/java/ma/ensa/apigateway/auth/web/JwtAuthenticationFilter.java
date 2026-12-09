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
    private static final PathPattern CITIZEN = new PathPatternParser().parse("/api/citizen/**");

    private static final Logger log = LoggerFactory.getLogger(JwtAuthenticationFilter.class);

    /** The organization a user who belongs to several picks for this request. */
    public static final String ORGANIZATION_CHOICE = "X-Tiko-Organization";

    private final TokenAuthenticator authenticator;
    private final CallerContextResolver contexts;
    private final ContextSigner signer;
    private final List<PathPattern> publicPaths;

    @org.springframework.beans.factory.annotation.Value("${tiko.tenant.domain:}")
    private String tenantDomain = "";

    public JwtAuthenticationFilter(TokenAuthenticator authenticator, CallerContextResolver contexts, ContextSigner signer,
                                   JwtProperties properties) {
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
            String path = pathWithinApplication(request);
            if (!tenantDomain.isBlank() && !isPortalHost(request.getServerName())
                    && path.startsWith("/api/public/organizations/")) {
                String slug = path.substring("/api/public/organizations/".length()).split("/", 2)[0];
                try {
                    String tenant = contexts.tenantForHost(request.getServerName());
                    if (tenant == null || !("org-" + tenant).equals(slug)) {
                        refuse(response, HttpServletResponse.SC_NOT_FOUND, "NOT_FOUND");
                        return;
                    }
                } catch (CallerContextResolver.PlatformUnavailableException unavailable) {
                    refuse(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "PLATFORM_UNAVAILABLE");
                    return;
                }
            }
            // still wrapped: a public path must not be a way to smuggle in X-Auth-* headers
            chain.doFilter(new AuthenticatedRequest(request, Map.of()), response);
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
            String host = request.getServerName();
            String tenant = organizationFromHost(host, tenantDomain);
            if (!tenantDomain.isBlank() && !isPortalHost(host)) {
                tenant = contexts.tenantForHost(host);
                if (tenant == null) {
                    refuse(response, HttpServletResponse.SC_NOT_FOUND, "NOT_FOUND");
                    return;
                }
            }
            if (pathWithinApplication(request).equals("/api/platform/access") || pathWithinApplication(request).equals("/api/platform/invitations/accept")) {
                if (!user.emailVerified()) { refuse(response, 403, "EMAIL_UNVERIFIED"); return; }
                context = new TenantContext(user.subject(), user.email(), "", "", "IDENTITY", List.of(), false);
            } else if (CITIZEN.matches(PathContainer.parsePath(pathWithinApplication(request)))) {
                if (!user.emailVerified()) { refuse(response, 403, "EMAIL_UNVERIFIED"); return; }
                String requested = request.getHeader(ORGANIZATION_CHOICE);
                if (tenant != null && requested != null && !requested.isBlank() && !tenant.equalsIgnoreCase(requested)) {
                    refuse(response, 403, "FORBIDDEN");
                    return;
                }
                if (tenant == null && requested != null && !requested.isBlank()) {
                    try { tenant = java.util.UUID.fromString(requested).toString(); }
                    catch (IllegalArgumentException invalid) { refuse(response, 400, "INVALID"); return; }
                }
                if (tenant == null || tenant.isBlank()) { refuse(response, 403, "ORGANIZATION_REQUIRED"); return; }
                context = new TenantContext(user.subject(), user.email(), tenant, "", TenantContext.CITIZEN, List.of(), false);
                boolean enrollment = "POST".equals(request.getMethod()) && "/api/citizen/enrollment".equals(pathWithinApplication(request));
                if (!contexts.citizenMembership(context, enrollment)) {
                    refuse(response, 403, enrollment ? "ORG_NOT_ACTIVE" : "ENROLLMENT_REQUIRED");
                    return;
                }
                if (enrollment) { response.setStatus(204); return; }
            } else {
                if ("".equals(tenant)) {
                    refuse(response, HttpServletResponse.SC_NOT_FOUND, "NOT_FOUND");
                    return;
                }
                String requested = tenant == null ? request.getHeader(ORGANIZATION_CHOICE) : tenant;
                context = contexts.resolve(user, requested, request.getMethod(),
                        request.getRequestURI() + (request.getQueryString() == null ? "" : "?" + request.getQueryString()));
                if (tenant != null && !tenant.equals(context.organizationId())) {
                    refuse(response, HttpServletResponse.SC_FORBIDDEN, "FORBIDDEN");
                    return;
                }
            }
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

    @org.springframework.beans.factory.annotation.Value("${tiko.portal.host:localhost}")
    private String portalHost = "localhost";

    private boolean isPortalHost(String host) {
        return host.equalsIgnoreCase(portalHost) || host.equalsIgnoreCase("localhost") || host.equals("127.0.0.1");
    }

    static String organizationFromHost(String host, String configuredDomain) {
        if (host == null || configuredDomain.isBlank()) return null;
        String domain = configuredDomain.strip().toLowerCase(java.util.Locale.ROOT);
        String lower = host.toLowerCase(java.util.Locale.ROOT);
        if (!lower.endsWith("." + domain)) return null;
        String slug = lower.substring(0, lower.length() - domain.length() - 1);
        return ma.ensa.tiko.context.TenantSlug.parse(slug).map(java.util.UUID::toString).orElse("");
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
