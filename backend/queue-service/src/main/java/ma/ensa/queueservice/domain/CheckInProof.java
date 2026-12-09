package ma.ensa.queueservice.domain;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;

@Component
public class CheckInProof {
    private static final long VALIDITY_SECONDS = 90;
    private final SecretKeySpec key;
    private final ma.ensa.tiko.context.OrganizationArrivalProof organizationProof;

    public CheckInProof(@Value("${tiko.context.key}") String key) {
        this.key = new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        this.organizationProof = new ma.ensa.tiko.context.OrganizationArrivalProof(key);
    }

    String issue(Long queueId, Instant now) {
        long expiresAt = now.getEpochSecond() + VALIDITY_SECONDS;
        return expiresAt + "." + signature(queueId, expiresAt);
    }

    boolean valid(String organizationId, Long queueId, String proof, Instant now) {
        if (proof == null || !proof.startsWith("o.")) return valid(queueId, proof, now);
        try {
            return organizationProof.valid(java.util.UUID.fromString(organizationId), proof, now);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    boolean valid(Long queueId, String proof, Instant now) {
        if (proof == null || proof.length() > 64) return false;
        int separator = proof.indexOf('.');
        if (separator < 1) return false;
        try {
            long expiresAt = Long.parseLong(proof.substring(0, separator));
            long current = now.getEpochSecond();
            if (expiresAt <= current || expiresAt > current + VALIDITY_SECONDS) return false;
            return MessageDigest.isEqual(signature(queueId, expiresAt).getBytes(StandardCharsets.US_ASCII),
                    proof.substring(separator + 1).getBytes(StandardCharsets.US_ASCII));
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private String signature(Long queueId, long expiresAt) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            byte[] message = ("tiko:appointment-arrival:" + queueId + ":" + expiresAt).getBytes(StandardCharsets.UTF_8);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(message));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Check-in signing unavailable", e);
        }
    }
}
