package ma.ensa.tiko.context;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

public final class OrganizationArrivalProof {
    private static final int MAX_LIFETIME_SECONDS = 120;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private final SecretKeySpec key;

    public OrganizationArrivalProof(String key) {
        this.key = new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }

    public String issue(UUID organization, Instant now, int lifetimeSeconds) {
        if (lifetimeSeconds < 15 || lifetimeSeconds > MAX_LIFETIME_SECONDS) {
            throw new IllegalArgumentException("Invalid check-in QR lifetime");
        }
        byte[] tokenId = new byte[8];
        RANDOM.nextBytes(tokenId);
        String payload = "o." + Long.toString(now.getEpochSecond(), 36) + "."
                + Long.toString(now.plusSeconds(lifetimeSeconds).getEpochSecond(), 36) + "." + URL_ENCODER.encodeToString(tokenId);
        return payload + "." + signature(organization, payload);
    }

    public boolean valid(UUID organization, String proof, Instant now) {
        if (proof == null || proof.length() > 100) return false;
        String[] fields = proof.split("\\.", -1);
        if (fields.length != 5 || !fields[0].equals("o") || !fields[3].matches("[A-Za-z0-9_-]{11}")) return false;
        try {
            long issued = Long.parseLong(fields[1], 36);
            long expires = Long.parseLong(fields[2], 36);
            long time = now.getEpochSecond();
            if (issued > time || issued < time - MAX_LIFETIME_SECONDS || expires <= time
                    || expires - issued > MAX_LIFETIME_SECONDS) return false;
            String payload = proof.substring(0, proof.lastIndexOf('.'));
            return MessageDigest.isEqual(signature(organization, payload).getBytes(StandardCharsets.US_ASCII),
                    fields[4].getBytes(StandardCharsets.US_ASCII));
        } catch (NumberFormatException failure) {
            return false;
        }
    }

    private String signature(UUID organization, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return URL_ENCODER.encodeToString(mac.doFinal(("tiko:organization-arrival:" + organization + ":" + payload)
                    .getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Organization check-in signing unavailable", e);
        }
    }
}
