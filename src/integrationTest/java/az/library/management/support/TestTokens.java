package az.library.management.support;

import az.library.management.security.SecurityConfig;
import az.library.management.security.SecurityProperties;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Signs test tokens with the same secret the test application uses, so tests can act as a librarian or a member
 * without a login round trip (login itself is tested in SecurityIT).
 */
public final class TestTokens {

    public static final String SECRET = "integration-test-secret-0123456789-abcdefghij";

    private static final JwtEncoder ENCODER;

    static {
        SecurityConfig config = new SecurityConfig();
        ENCODER = config.jwtEncoder(config.jwtSigningKey(
                new SecurityProperties(SECRET, Duration.ofHours(1), List.of(), 5, Duration.ofMinutes(15))));
    }

    private TestTokens() {
    }

    public static String librarian() {
        return token("librarian", "LIBRARIAN", null, Instant.now().plus(Duration.ofHours(1)));
    }

    public static String member(long memberId) {
        return token("member" + memberId, "MEMBER", memberId, Instant.now().plus(Duration.ofHours(1)));
    }

    public static String expiredLibrarian() {
        return token("librarian", "LIBRARIAN", null, Instant.now().minus(Duration.ofHours(1)));
    }

    private static String token(String subject, String role, Long memberId, Instant expiresAt) {
        JwtClaimsSet.Builder claims = JwtClaimsSet.builder().subject(subject).claim("role", role)
                .issuedAt(expiresAt.minus(Duration.ofHours(1))).expiresAt(expiresAt);
        if (memberId != null) {
            claims.claim("memberId", memberId);
        }
        return ENCODER.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims.build()))
                .getTokenValue();
    }
}
