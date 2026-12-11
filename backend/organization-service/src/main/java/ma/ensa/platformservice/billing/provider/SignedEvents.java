package ma.ensa.platformservice.billing.provider;

import ma.ensa.platformservice.billing.provider.PaymentProvider.InvalidSignatureException;
import ma.ensa.platformservice.billing.provider.PaymentProvider.ProviderEvent;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Stripe's webhook signature scheme, used by both providers: header
 * {@code Stripe-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256 of "t.rawBody">}. A signature
 * older than the tolerance is refused, which stops the replay of a captured event.
 * The event body is Stripe's event object; only the fields the platform needs are read.
 */
public final class SignedEvents {

    public static final String HEADER = "Stripe-Signature";
    static final Duration TOLERANCE = Duration.ofMinutes(5);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private SignedEvents() {
    }

    public static String sign(byte[] rawBody, String secret, Instant at) {
        long t = at.getEpochSecond();
        return "t=" + t + ",v1=" + hmac(secret, t + "." + new String(rawBody, StandardCharsets.UTF_8));
    }

    public static ProviderEvent verify(byte[] rawBody, String header, String secret, Clock clock) {
        if (secret == null || secret.isBlank()) {
            throw new InvalidSignatureException("no webhook secret configured");
        }
        if (header == null || header.isBlank() || rawBody == null) {
            throw new InvalidSignatureException("missing signature");
        }
        Long t = null;
        java.util.List<String> signatures = new java.util.ArrayList<>();
        for (String part : header.split(",")) {
            String[] kv = part.trim().split("=", 2);
            if (kv.length != 2) {
                continue;
            }
            if ("t".equals(kv[0])) {
                try {
                    t = Long.parseLong(kv[1]);
                } catch (NumberFormatException e) {
                    throw new InvalidSignatureException("bad timestamp");
                }
            } else if ("v1".equals(kv[0])) {
                signatures.add(kv[1]);
            }
        }
        if (t == null || signatures.isEmpty()) {
            throw new InvalidSignatureException("malformed signature header");
        }
        Duration age = Duration.between(Instant.ofEpochSecond(t), clock.instant()).abs();
        if (age.compareTo(TOLERANCE) > 0) {
            throw new InvalidSignatureException("signature timestamp outside the tolerance");
        }
        byte[] expected = hmac(secret, t + "." + new String(rawBody, StandardCharsets.UTF_8)).getBytes(StandardCharsets.US_ASCII);
        boolean match = signatures.stream().anyMatch(s -> MessageDigest.isEqual(expected, s.getBytes(StandardCharsets.US_ASCII)));
        if (!match) {
            throw new InvalidSignatureException("signature mismatch");
        }
        return parse(rawBody);
    }

    static ProviderEvent parse(byte[] rawBody) {
        try {
            JsonNode event = JSON.readTree(rawBody);
            String id = event.path("id").asString("");
            String type = event.path("type").asString("");
            long created = event.path("created").asLong(0);
            if (id.isBlank() || type.isBlank() || created <= 0) {
                throw new InvalidSignatureException("not an event");
            }
            JsonNode object = event.path("data").path("object");
            String paymentId = object.path("metadata").path("payment_id").asString("");
            UUID payment = null;
            if (!paymentId.isBlank()) {
                try {
                    payment = UUID.fromString(paymentId);
                } catch (IllegalArgumentException ignored) {
                    payment = null;
                }
            }
            return new ProviderEvent(id, type, Instant.ofEpochSecond(created), object.path("id").asString(""),
                    "paid".equals(object.path("payment_status").asString("")), payment);
        } catch (JacksonException e) {
            throw new InvalidSignatureException("unreadable event");
        }
    }

    /** Builds a Stripe-shaped "checkout.session.completed" event (used by the fake provider). */
    public static byte[] checkoutCompleted(String eventId, Instant created, String sessionId, UUID paymentId, boolean paid) {
        var root = JSON.createObjectNode();
        root.put("id", eventId);
        root.put("object", "event");
        root.put("type", ProviderEvent.CHECKOUT_COMPLETED);
        root.put("created", created.getEpochSecond());
        var object = root.putObject("data").putObject("object");
        object.put("id", sessionId);
        object.put("object", "checkout.session");
        object.put("payment_status", paid ? "paid" : "unpaid");
        object.putObject("metadata").put("payment_id", paymentId.toString());
        return JSON.writeValueAsBytes(root);
    }

    private static String hmac(String secret, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
