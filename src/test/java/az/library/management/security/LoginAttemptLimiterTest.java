package az.library.management.security;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

/** Unit test for LoginAttemptLimiter: 5 attempts per IP and username within 15 minutes, then further ones are blocked. */
class LoginAttemptLimiterTest {

    private Instant now = Instant.parse("2026-11-24T10:00:00Z");
    private final Clock clock = new Clock() {
        public ZoneOffset getZone() { return ZoneOffset.UTC; }
        public Clock withZone(java.time.ZoneId zone) { return this; }
        public Instant instant() { return now; }
    };
    private final LoginAttemptLimiter limiter = new LoginAttemptLimiter(
            new SecurityProperties("x".repeat(32), Duration.ofHours(1), 5, Duration.ofMinutes(15)), clock);

    @Test
    void fiveAttemptsAreAllowedThenTheSameIpAndUsernameIsBlockedUntilTheWindowEnds() {
        for (int i = 0; i < 5; i++) {
            assertThat(limiter.tryAttempt("1.2.3.4", "aysel")).as("attempt %d", i + 1).isTrue();
        }

        assertThat(limiter.tryAttempt("1.2.3.4", "aysel")).as("sixth attempt").isFalse();
        assertThat(limiter.tryAttempt("1.2.3.4", "rashad")).as("other username").isTrue();
        assertThat(limiter.tryAttempt("5.6.7.8", "aysel")).as("other IP").isTrue();

        now = now.plus(Duration.ofMinutes(15));
        assertThat(limiter.tryAttempt("1.2.3.4", "aysel")).as("after the window").isTrue();
    }

    @Test
    void successResetsTheCount() {
        for (int i = 0; i < 4; i++) {
            limiter.tryAttempt("1.2.3.4", "aysel");
        }
        limiter.recordSuccess("1.2.3.4", "aysel");

        for (int i = 0; i < 5; i++) {
            assertThat(limiter.tryAttempt("1.2.3.4", "aysel")).as("attempt %d after the success", i + 1).isTrue();
        }
        assertThat(limiter.tryAttempt("1.2.3.4", "aysel")).isFalse();
    }
}
