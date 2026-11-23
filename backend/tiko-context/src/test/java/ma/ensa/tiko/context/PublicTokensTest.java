package ma.ensa.tiko.context;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** Step 2D: the customer's secrets and the public rate limits. */
class PublicTokensTest {

    @Test
    void tokensAre256BitsAndNeverRepeat() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 10_000; i++) {
            String token = PublicTokens.newToken();
            assertThat(token).hasSize(43).matches("[A-Za-z0-9_-]{43}");
            assertThat(seen.add(token)).isTrue();
        }
        assertThat(PublicTokens.wellFormed("short")).isFalse();
        assertThat(PublicTokens.wellFormed("a".repeat(43) + "/")).isFalse();
        assertThat(PublicTokens.wellFormed(null)).isFalse();
    }

    @Test
    void onlyTheHashIsKeptAndComparedInConstantTime() {
        String token = PublicTokens.newToken();
        String hash = PublicTokens.hash(token);
        assertThat(hash).hasSize(64).doesNotContain(token);
        assertThat(PublicTokens.sameHash(hash, PublicTokens.hash(token))).isTrue();
        assertThat(PublicTokens.sameHash(hash, PublicTokens.hash(token + "x"))).isFalse();
        assertThat(PublicTokens.sameHash(hash, null)).isFalse();
    }

    @Test
    void theRateLimiterCountsPerKeyAndWindow() {
        Instant[] now = {Instant.parse("2026-11-23T10:00:00Z")};
        Clock clock = new Clock() {
            public ZoneOffset getZone() { return ZoneOffset.UTC; }
            public Clock withZone(java.time.ZoneId zone) { return this; }
            public Instant instant() { return now[0]; }
        };
        RateLimiter limiter = new RateLimiter(clock);
        for (int i = 0; i < 3; i++) {
            assertThat(limiter.tryAcquire("ip:1", 3, Duration.ofMinutes(1))).isTrue();
        }
        assertThat(limiter.tryAcquire("ip:1", 3, Duration.ofMinutes(1))).isFalse();
        assertThat(limiter.tryAcquire("ip:2", 3, Duration.ofMinutes(1))).isTrue();
        now[0] = now[0].plusSeconds(61);
        assertThat(limiter.tryAcquire("ip:1", 3, Duration.ofMinutes(1))).isTrue();
    }
}
