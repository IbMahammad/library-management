package az.library.management.service;

import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.model.entity.AppUserEntity;
import az.library.management.model.request.LoginRequest;
import az.library.management.model.response.LoginResponse;
import az.library.management.repository.AppUserRepository;
import az.library.management.security.CurrentUser;
import az.library.management.security.LoginAttemptLimiter;
import az.library.management.security.SecurityProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;

/**
 * Checks a username and password and issues a signed JWT. A wrong username and a wrong password give the same
 * error and take about the same time, so a caller cannot find out which usernames exist.
 */
@Slf4j
@Service
public class AuthService {

    private static final int MAX_PASSWORD_BYTES = 72;

    private final AppUserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtEncoder jwtEncoder;
    private final LoginAttemptLimiter limiter;
    private final SecurityProperties properties;
    private final Clock clock;
    /** Compared against when the username does not exist, so that case costs one BCrypt check too. */
    private final String dummyHash;

    public AuthService(AppUserRepository userRepository, PasswordEncoder passwordEncoder, JwtEncoder jwtEncoder,
                       LoginAttemptLimiter limiter, SecurityProperties properties, Clock clock) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtEncoder = jwtEncoder;
        this.limiter = limiter;
        this.properties = properties;
        this.clock = clock;
        this.dummyHash = passwordEncoder.encode("dummy-password-for-unknown-users");
    }

    /**
     * Not @Transactional on purpose: a transaction would keep a database connection busy during the slow BCrypt
     * check, so a few parallel logins could take the whole connection pool. The one SELECT runs on its own.
     */
    public LoginResponse login(LoginRequest request, String clientIp) {
        String username = request.username().strip().toLowerCase(Locale.ROOT);
        // Counted before the password check; a successful login clears the count again.
        if (!limiter.tryAttempt(clientIp, username)) {
            throw new ApiException(ErrorCode.TOO_MANY_ATTEMPTS);
        }
        // BCrypt reads at most 72 bytes and throws for longer input; such a password can never be right.
        if (request.password().getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            throw failedLogin(clientIp);
        }
        Optional<AppUserEntity> user = userRepository.findByUsername(username);
        // Always run exactly one BCrypt comparison, whether or not the user exists.
        String hash = dummyHash;
        if (user.isPresent()) {
            hash = user.get().getPasswordHash();
        }
        boolean passwordMatches = passwordEncoder.matches(request.password(), hash);
        if (user.isEmpty() || !passwordMatches || !user.get().isEnabled()) {
            throw failedLogin(clientIp);
        }
        limiter.recordSuccess(clientIp, username);
        return new LoginResponse(issueToken(user.get()), "Bearer", properties.jwtTtl().toSeconds());
    }

    /**
     * Logs the failure and builds the 401 (the limiter already counted the attempt). Only the IP is logged: the
     * username is text typed by the client and could forge extra log lines (log injection).
     */
    private ApiException failedLogin(String clientIp) {
        log.info("Failed login from {}", clientIp);
        return new ApiException(ErrorCode.UNAUTHORIZED);
    }

    private String issueToken(AppUserEntity user) {
        Instant now = clock.instant();
        JwtClaimsSet.Builder claims = JwtClaimsSet.builder()
                .issuer("library-management")
                .subject(user.getUsername())
                .issuedAt(now)
                .expiresAt(now.plus(properties.jwtTtl()))
                .claim(CurrentUser.ROLE_CLAIM, user.getRole().name());
        if (user.getMemberId() != null) {
            claims.claim(CurrentUser.MEMBER_ID_CLAIM, user.getMemberId());
        }
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        return jwtEncoder.encode(JwtEncoderParameters.from(header, claims.build())).getTokenValue();
    }
}
