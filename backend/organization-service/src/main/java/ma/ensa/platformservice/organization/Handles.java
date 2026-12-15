package ma.ensa.platformservice.organization;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * The readable address of an organization: {@code <handle>.<tenant domain>} (fit.tiko.ma). The
 * UUID stays the tenant key everywhere; the handle only names the address and can change.
 */
public final class Handles {
    private static final java.util.regex.Pattern FORMAT = java.util.regex.Pattern.compile("^[a-z0-9](?:[a-z0-9-]{1,38}[a-z0-9])$");
    private static final Set<String> RESERVED = Set.of("www", "api", "app", "auth", "admin", "tiko", "mail", "portal",
            "static", "assets", "platform", "localhost", "keycloak", "login", "status", "support", "help", "docs");

    private Handles() { }

    /** "Clinique Fès-Atlas" -> "clinique-fes-atlas"; null when nothing readable is left. */
    public static String suggest(String name) {
        if (name == null) return null;
        String ascii = Normalizer.normalize(name, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        String slug = ascii.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(?:^-+)|(?:-+$)", "");
        if (slug.length() > 30) slug = slug.substring(0, 30).replaceAll("-+$", "");
        return isValid(slug) ? slug : null;
    }

    /** The fallback when the readable one is taken: the name plus the start of the id. */
    public static String suffixed(String base, UUID id) {
        String start = id.toString().substring(0, 6);
        return base == null ? "org-" + id.toString().substring(0, 8) : base + "-" + start;
    }

    public static boolean isValid(String handle) {
        return handle != null && FORMAT.matcher(handle).matches() && !RESERVED.contains(handle)
                && !handle.contains("--") && !handle.matches("org-[0-9a-f-]{32,}");
    }
}
