package ma.ensa.tiko.context;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.server.PathContainer;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

/**
 * The door of every service. A request is served only if it carries a caller context signed by
 * the api-gateway (see {@link ContextSigner}), except on the few public paths configured with
 * tiko.context.public-paths (and /actuator/health). X-Auth-* headers without a valid signature
 * are refused with 401, whoever sent them.
 * <p>
 * Two rules are enforced here for every write (any method but GET/HEAD/OPTIONS), so no endpoint
 * can forget them: an organization that is not usable (only ACTIVE and PAST_DUE are) cannot
 * change anything, and a read-only membership cannot either. SERVICE callers and the paths in
 * tiko.context.write-exempt-paths are not subject to these two rules.
 */
public class TenantContextFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(TenantContextFilter.class);
    private static final Set<String> READS = Set.of("GET", "HEAD", "OPTIONS");

    private final ContextSigner signer;
    private final List<PathPattern> publicPaths;
    private final List<PathPattern> writeExemptPaths;
    private final List<PathPattern> servicePaths;

    public TenantContextFilter(ContextSigner signer, List<String> publicPaths, List<String> writeExemptPaths,
                               List<String> servicePaths) {
        this.signer = signer;
        PathPatternParser parser = new PathPatternParser();
        this.publicPaths = java.util.stream.Stream.concat(publicPaths.stream(), java.util.stream.Stream.of("/actuator/health/**", "/actuator/health"))
                .map(parser::parse).toList();
        this.writeExemptPaths = writeExemptPaths.stream().map(parser::parse).toList();
        this.servicePaths = servicePaths.stream().map(parser::parse).toList();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = path(request);
        TenantContextHolder.clear();
        try {
            if (matches(publicPaths, path)) {
                // no caller on a public path, even if X-Auth-* headers were sent
                chain.doFilter(request, response);
                return;
            }
            TenantContext context;
            try {
                context = signer.verify(request::getHeader, request.getMethod(), path);
            } catch (ContextSigner.InvalidContextException e) {
                log.debug("refused {} {}: {}", request.getMethod(), path, e.getMessage());
                refuse(response, 401, "UNAUTHENTICATED");
                return;
            }
            // backend-to-backend paths accept SERVICE callers only, and SERVICE callers nothing else
            if (context.isService() != matches(servicePaths, path)) {
                refuse(response, 403, "FORBIDDEN");
                return;
            }
            // SUPPORT reads, never writes: everywhere, whatever the path, the plan or a support grant
            if (!READS.contains(request.getMethod()) && TenantContext.SUPPORT.equals(context.role())) {
                refuse(response, 403, "FORBIDDEN");
                return;
            }
            if (!READS.contains(request.getMethod()) && !context.isService() && !matches(writeExemptPaths, path)) {
                if (context.hasOrganization() && !TenantContext.CITIZEN.equals(context.role()) && !context.organizationUsable()) {
                    refuse(response, 403, "SUSPENDED".equals(context.organizationStatus()) ? "ORG_SUSPENDED" : "ORG_NOT_ACTIVE");
                    return;
                }
                if (context.readOnly()) {
                    refuse(response, 403, "READ_ONLY");
                    return;
                }
            }
            log.debug("accepted {} {} as {} of {} ({})", request.getMethod(), path, context.role(), context.organizationId(), context.siteIds());
            TenantContextHolder.set(context);
            chain.doFilter(request, response);
        } finally {
            TenantContextHolder.clear();
        }
    }

    private static boolean matches(List<PathPattern> patterns, String path) {
        PathContainer container = PathContainer.parsePath(path);
        return patterns.stream().anyMatch(pattern -> pattern.matches(container));
    }

    private static String path(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String context = request.getContextPath();
        if (context != null && !context.isEmpty() && uri.startsWith(context)) {
            uri = uri.substring(context.length());
        }
        return uri.isEmpty() ? "/" : uri;
    }

    static void refuse(HttpServletResponse response, int status, String code) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"code\":\"" + code + "\",\"status\":" + status + "}");
    }
}
