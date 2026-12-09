package ma.ensa.queueservice.domain;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CheckInProofTest {
    @Test
    void proofIsBoundToTheQueueAndExpires() {
        CheckInProof service = new CheckInProof("test-secret-long-enough-for-local-tests");
        Instant now = Instant.parse("2026-12-07T09:00:00Z");
        String proof = service.issue(42L, now);

        assertTrue(service.valid(42L, proof, now.plusSeconds(45)));
        assertFalse(service.valid(43L, proof, now));
        assertFalse(service.valid(42L, proof, now.plusSeconds(90)));
        assertFalse(service.valid(42L, proof + "x", now));
    }
}
