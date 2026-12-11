package ma.ensa.apigateway;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the explicit gateway routes: every path the frontend calls must be mapped to its service
 * by a named route, and nothing may fall back to a catch-all.
 */
class GatewayRoutesTest {

    private static final List<String> FRONTEND_PATHS = List.of(
            "/api/platform/plans",
            "/api/platform/signup",
            "/api/platform/me",
            "/api/platform/sites",
            "/api/platform/staff",
            "/api/platform/webhooks/stripe",
            "/api/platform/payments/fake/complete",
            "/api/public/queues/k7p2xqmm4h2a",
            "/api/public/queues/k7p2xqmm4h2a/tickets",
            "/api/public/tickets/ce9b27c9-52c0-4dd1-9ae3-f62f34f8e98f",
            "/api/queues",
            "/api/queues/1",
            "/api/queues/1/counter",
            "/api/queues/1/call-next",
            "/api/queues/1/status",
            "/api/tickets/ce9b27c9-52c0-4dd1-9ae3-f62f34f8e98f/served",
            "/api/tickets/ce9b27c9-52c0-4dd1-9ae3-f62f34f8e98f/no-show",
            "/api/site-hours/0f8fad5b-d9cb-469f-a165-70867728950e",
            "/api/public/organizations/org-example",
            "/api/public/organizations/org-example/queues",
            "/api/citizen/me",
            "/api/citizen/appointments",
            "/api/appointments",
            "/api/appointments/ce9b27c9-52c0-4dd1-9ae3-f62f34f8e98f/complete",
            // step 2C: plan modules and exports
            "/api/stats", "/api/stats/full", "/api/export/full", "/api/tickets/export",
            "/api/tickets/ce9b27c9-52c0-4dd1-9ae3-f62f34f8e98f/transfer",
            "/api/appointments/export", "/api/appointments/export/full",
            "/api/platform/audit", "/api/platform/admin/audit", "/api/platform/support-access", "/api/platform/export/full");

    private static Map<String, String> uriByRoute;
    private static Map<String, List<String>> patternsByRoute;

    @BeforeAll
    static void parseRouteConfiguration() throws IOException {
        Properties properties = new Properties();
        try (InputStream in = GatewayRoutesTest.class.getResourceAsStream("/application.properties")) {
            properties.load(in);
        }
        Map<Integer, String> ids = new TreeMap<>();
        Map<Integer, String> uris = new TreeMap<>();
        Map<Integer, String> predicates = new TreeMap<>();
        for (String name : properties.stringPropertyNames()) {
            String prefix = "spring.cloud.gateway.server.webmvc.routes[";
            if (!name.startsWith(prefix)) {
                continue;
            }
            int close = name.indexOf(']', prefix.length());
            int index = Integer.parseInt(name.substring(prefix.length(), close));
            String rest = name.substring(close + 2);
            String value = properties.getProperty(name);
            switch (rest) {
                case "id" -> ids.put(index, value);
                case "uri" -> uris.put(index, value);
                case "predicates[0]" -> predicates.put(index, value);
                default -> {
                }
            }
        }
        uriByRoute = new LinkedHashMap<>();
        patternsByRoute = new LinkedHashMap<>();
        for (Integer index : ids.keySet()) {
            String id = ids.get(index);
            uriByRoute.put(id, uris.get(index));
            String predicate = predicates.get(index);
            assertTrue(predicate.startsWith("Path="), "route " + id + " must be path-routed");
            patternsByRoute.put(id, List.of(predicate.substring("Path=".length()).split(",")));
        }
    }

    /**
     * Public without a token: plans, signup, and the payment provider's events (the platform checks
     * the provider's signature on the raw body). Nothing else of the platform is public.
     */
    @Test
    void onlyThePlannedPlatformPathsArePublic() throws IOException {
        Properties properties = new Properties();
        try (InputStream in = GatewayRoutesTest.class.getResourceAsStream("/application.properties")) {
            properties.load(in);
        }
        List<String> publicPaths = new ArrayList<>();
        for (int i = 0; properties.getProperty("provider.jwt.public-paths[" + i + "]") != null; i++) {
            publicPaths.add(properties.getProperty("provider.jwt.public-paths[" + i + "]"));
        }
        assertEquals(List.of("/actuator/**", "/auth/keys", "/api/platform/plans", "/api/platform/signup", "/api/platform/signup/**",
                "/api/platform/webhooks/**", "/api/platform/payments/fake/**", "/api/public/queues/**", "/api/public/tickets/**", "/api/public/appointments/**", "/api/public/organizations/**", "/api/public/live/tickets/*", "/api/public/tenant"), publicPaths);
    }

    @Test
    void everyFrontendEndpointHasAnExplicitRoute() {
        for (String path : FRONTEND_PATHS) {
            assertFalse(
                    patternsByRoute.entrySet().stream()
                            .filter(route -> route.getValue().stream().anyMatch(pattern -> matches(pattern, path)))
                            .toList().isEmpty(),
                    "no gateway route matches frontend path " + path);
        }
    }

    @Test
    void routesGoToTheExpectedServices() {
        assertEquals(Set.of("appointment-service", "organization-service", "queue-tickets", "queue-queues", "queue-site-hours", "queue-public", "queue-stats", "user-service", "ticket-service", "notification-live", "onboarding-service"),
                uriByRoute.keySet());
        assertTrue(uriByRoute.get("appointment-service").contains("APPOINTMENT_SERVICE_URL"));
        assertTrue(uriByRoute.get("organization-service").contains("PLATFORM_SERVICE_URL"));
        assertTrue(uriByRoute.get("queue-tickets").contains("QUEUE_SERVICE_URL"));
        assertTrue(uriByRoute.get("queue-queues").contains("QUEUE_SERVICE_URL"));
        assertTrue(uriByRoute.get("queue-site-hours").contains("QUEUE_SERVICE_URL"));
        assertTrue(uriByRoute.get("queue-public").contains("QUEUE_SERVICE_URL"));
        assertTrue(uriByRoute.get("ticket-service").contains("TICKET_SERVICE_URL"));
        assertTrue(uriByRoute.get("queue-stats").contains("QUEUE_SERVICE_URL"));
    }

    /** Services that do not verify the signed context must not be reachable, nor backend-only paths. */
    @Test
    void unsignedServicesAndInternalPathsAreNotRouted() {
        for (String path : List.of("/internal/context", "/api/internal/context", "/api/staff/sites/x/staff",
                "/api/profile/preferences", "/api/notifications", "/api/establishments")) {
            assertTrue(patternsByRoute.values().stream().flatMap(List::stream).noneMatch(pattern -> matches(pattern, path)),
                    "path " + path + " must not be routed");
        }
    }

    @Test
    void thereIsNoApiCatchAll() {
        assertFalse(allPatterns().contains("/api/**"));
        assertFalse(allPatterns().stream().anyMatch(pattern -> pattern.endsWith("/api/**")));
    }

    @Test
    void basePathsHaveTheirOwnPatterns() {
        assertEquals(Set.of("/api/queues", "/api/queues/**"), Set.copyOf(patternsByRoute.get("queue-queues")));
        assertEquals(Set.of("/api/appointments", "/api/appointments/**", "/api/public/appointments/**", "/api/citizen/appointments/**"), Set.copyOf(patternsByRoute.get("appointment-service")));
        assertEquals(Set.of("/api/platform/**", "/api/public/organizations/{slug}"), Set.copyOf(patternsByRoute.get("organization-service")));
    }

    @Test
    void onlyTheTicketServiceOwnsPublicTicketRoutes() {
        for (String path : List.of("/api/public/queues/qr-a/tickets", "/api/public/tickets/id",
                "/api/public/tickets/id/cancel", "/api/public/tickets/id/departure")) {
            assertEquals(List.of("ticket-service"), patternsByRoute.entrySet().stream()
                    .filter(route -> route.getValue().stream().anyMatch(pattern -> matches(pattern, path)))
                    .map(Map.Entry::getKey).toList());
        }
    }

    private static boolean matches(String pattern, String path) {
        return new org.springframework.web.util.pattern.PathPatternParser().parse(pattern)
                .matches(org.springframework.http.server.PathContainer.parsePath(path));
    }

    private static List<String> allPatterns() {
        List<String> all = new ArrayList<>();
        patternsByRoute.values().forEach(all::addAll);
        return all;
    }
}
