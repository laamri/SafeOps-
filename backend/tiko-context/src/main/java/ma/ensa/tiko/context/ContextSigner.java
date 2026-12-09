package ma.ensa.tiko.context;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Signs and verifies the caller context with HMAC-SHA256 and a key only the gateway and the
 * services know. The signature covers the context, the HTTP method, the path and a timestamp,
 * so a captured header set cannot be replayed on another endpoint or after {@link #maxAge}.
 * Without the key, X-Auth-* headers are worthless: a service refuses them.
 */
public class ContextSigner {

    public static final int MIN_KEY_LENGTH = 32;

    private final byte[] key;
    private final Clock clock;
    private final Duration maxAge;

    public ContextSigner(String key, Clock clock, Duration maxAge) {
        if (key == null || key.length() < MIN_KEY_LENGTH) {
            throw new IllegalArgumentException("tiko.context.key must be at least " + MIN_KEY_LENGTH + " characters");
        }
        this.key = key.getBytes(StandardCharsets.UTF_8);
        this.clock = clock;
        this.maxAge = maxAge;
    }

    /** The headers to send with a request made on behalf of {@code context}. */
    public Map<String, String> sign(TenantContext context, String method, String path) {
        String timestamp = Long.toString(clock.millis());
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put(ContextHeaders.SUBJECT, context.subject());
        headers.put(ContextHeaders.EMAIL, context.email());
        headers.put(ContextHeaders.ORGANIZATION, context.organizationId());
        headers.put(ContextHeaders.ORGANIZATION_STATUS, context.organizationStatus());
        headers.put(ContextHeaders.ROLE, context.role());
        headers.put(ContextHeaders.SITES, String.join(",", context.siteIds()));
        headers.put(ContextHeaders.READ_ONLY, Boolean.toString(context.readOnly()));
        headers.put(ContextHeaders.MODULES, String.join(",", context.modules()));
        headers.put(ContextHeaders.TIMESTAMP, timestamp);
        headers.put(ContextHeaders.SIGNATURE, mac(canonical(context, method, path, timestamp)));
        return headers;
    }

    /**
     * @param header reads one request header (null when absent)
     * @throws InvalidContextException when the headers are missing, altered, expired or signed with another key
     */
    public TenantContext verify(Function<String, String> header, String method, String path) {
        String signature = header.apply(ContextHeaders.SIGNATURE);
        String timestamp = header.apply(ContextHeaders.TIMESTAMP);
        if (signature == null || timestamp == null) {
            throw new InvalidContextException("no signed caller context");
        }
        long sentAt;
        try {
            sentAt = Long.parseLong(timestamp);
        } catch (NumberFormatException e) {
            throw new InvalidContextException("bad timestamp");
        }
        if (Math.abs(clock.millis() - sentAt) > maxAge.toMillis()) {
            throw new InvalidContextException("caller context expired");
        }
        String readOnly = header.apply(ContextHeaders.READ_ONLY);
        if (readOnly != null && !readOnly.equals("true") && !readOnly.equals("false")) {
            throw new InvalidContextException("bad read-only flag");
        }
        String sites = header.apply(ContextHeaders.SITES);
        String modules = header.apply(ContextHeaders.MODULES);
        TenantContext context = new TenantContext(
                header.apply(ContextHeaders.SUBJECT), header.apply(ContextHeaders.EMAIL),
                header.apply(ContextHeaders.ORGANIZATION), header.apply(ContextHeaders.ORGANIZATION_STATUS),
                header.apply(ContextHeaders.ROLE),
                sites == null || sites.isBlank() ? List.of() : Arrays.asList(sites.split(",")),
                "true".equals(readOnly),
                modules == null || modules.isBlank() ? List.of() : Arrays.asList(modules.split(",")));
        byte[] expected = mac(canonical(context, method, path, timestamp)).getBytes(StandardCharsets.US_ASCII);
        if (!MessageDigest.isEqual(expected, signature.getBytes(StandardCharsets.US_ASCII))) {
            throw new InvalidContextException("bad signature");
        }
        if (context.subject().isEmpty() || context.role().isEmpty() && context.hasOrganization()) {
            throw new InvalidContextException("incomplete caller context");
        }
        return context;
    }

    static String canonical(TenantContext c, String method, String path, String timestamp) {
        return String.join("\n", "tiko-context-v2", method.toUpperCase(), path, timestamp, c.subject(), c.email(),
                c.organizationId(), c.organizationStatus(), c.role(), String.join(",", c.siteIds()), Boolean.toString(c.readOnly()),
                String.join(",", c.modules()));
    }

    private String mac(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The caller context could not be trusted. */
    public static class InvalidContextException extends RuntimeException {
        public InvalidContextException(String message) {
            super(message);
        }
    }
}
