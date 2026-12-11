package ma.ensa.tiko.context;

import java.util.Optional;
import java.util.UUID;

public final class TenantSlug {
    private TenantSlug() {}

    public static Optional<UUID> parse(String slug) {
        if (slug == null || !slug.matches("org-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")) return Optional.empty();
        return Optional.of(UUID.fromString(slug.substring(4)));
    }
}
