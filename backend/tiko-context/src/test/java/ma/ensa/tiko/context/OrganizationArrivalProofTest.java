package ma.ensa.tiko.context;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class OrganizationArrivalProofTest {
    @Test
    void qrIsReusableByTheSameOrganizationAndExpires() {
        var proofs = new OrganizationArrivalProof("local-arrival-test-signing-key");
        var org = UUID.randomUUID();
        var now = Instant.parse("2026-12-01T09:00:00Z");
        String proof = proofs.issue(org, now, 30);
        assertTrue(proofs.valid(org, proof, now));
        assertTrue(proofs.valid(org, proof, now.plusSeconds(15)));
        assertFalse(proofs.valid(UUID.randomUUID(), proof, now));
        assertFalse(proofs.valid(org, proof, now.plusSeconds(30)));
        assertFalse(proofs.valid(org, proof + "X", now));
    }
}
