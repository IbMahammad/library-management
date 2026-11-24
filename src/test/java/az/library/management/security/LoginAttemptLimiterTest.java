package az.library.management.security;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Unit test for LoginAttemptLimiter: 5 failures per IP and username within 15 minutes block further attempts. */
class LoginAttemptLimiterTest {

    private Instant now = Instant.parse("2026-11-24T10:00:00Z");
    private final Clock clock = new Clock() {
        public ZoneOffset getZone() { return ZoneOffset.UTC; }
        public Clock withZone(java.time.ZoneId zone) { return this; }
        public Instant instant() { return now; }
    };
    private final LoginAttemptLimiter limiter = new LoginAttemptLimiter(
            new SecurityProperties("x".repeat(32), Duration.ofHours(1), List.of(), 5, Duration.ofMinutes(15)), clock);

    @Test
    void fiveFailuresBlockTheSameIpAndUsernameUntilTheWindowEnds() {
        for (int i = 0; i < 4; i++) {
            limiter.recordFailure("1.2.3.4", "aysel");
        }
        assertThat(limiter.isBlocked("1.2.3.4", "aysel")).isFalse();

        limiter.recordFailure("1.2.3.4", "aysel");
        assertThat(limiter.isBlocked("1.2.3.4", "aysel")).isTrue();
        assertThat(limiter.isBlocked("1.2.3.4", "rashad")).as("other username").isFalse();
        assertThat(limiter.isBlocked("5.6.7.8", "aysel")).as("other IP").isFalse();

        now = now.plus(Duration.ofMinutes(15));
        assertThat(limiter.isBlocked("1.2.3.4", "aysel")).isFalse();
    }

    @Test
    void successResetsTheCount() {
        for (int i = 0; i < 4; i++) {
            limiter.recordFailure("1.2.3.4", "aysel");
        }
        limiter.recordSuccess("1.2.3.4", "aysel");
        limiter.recordFailure("1.2.3.4", "aysel");

        assertThat(limiter.isBlocked("1.2.3.4", "aysel")).isFalse();
    }
}
