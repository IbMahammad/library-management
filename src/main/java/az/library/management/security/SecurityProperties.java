package az.library.management.security;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

/**
 * Security settings under {@code library.security.*}. The constructor rejects a missing or short JWT secret, so the
 * application refuses to start instead of signing tokens with a weak key.
 *
 * @param jwtSecret          HMAC key for signing tokens (env JWT_SECRET), at least 32 bytes
 * @param jwtTtl             how long a token is valid (default 1 hour)
 * @param corsAllowedOrigins browser origins allowed to call the API; empty = no cross-origin access
 * @param maxLoginFailures   failed logins per IP and username before 429 (default 5)
 * @param loginFailureWindow how long failed logins are remembered (default 15 minutes)
 */
@ConfigurationProperties(prefix = "library.security")
public record SecurityProperties(
        String jwtSecret,
        @DefaultValue("1h") Duration jwtTtl,
        @DefaultValue List<String> corsAllowedOrigins,
        @DefaultValue("5") int maxLoginFailures,
        @DefaultValue("15m") Duration loginFailureWindow) {

    public static final int MIN_SECRET_BYTES = 32;

    public SecurityProperties {
        if (jwtSecret == null || jwtSecret.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("JWT_SECRET must be set and at least " + MIN_SECRET_BYTES
                    + " bytes long (see .env.example for how to generate one)");
        }
    }
}
