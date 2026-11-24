package az.library.management.service;

import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.model.entity.AppUserEntity;
import az.library.management.model.request.LoginRequestV1;
import az.library.management.model.response.LoginResponseV1;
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
import org.springframework.transaction.annotation.Transactional;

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

    @Transactional(readOnly = true)
    public LoginResponseV1 login(LoginRequestV1 request, String clientIp) {
        String username = request.username().strip().toLowerCase(Locale.ROOT);
        if (limiter.isBlocked(clientIp, username)) {
            throw new ApiException(ErrorCode.TOO_MANY_ATTEMPTS);
        }
        Optional<AppUserEntity> user = userRepository.findByUsername(username);
        // Always run exactly one BCrypt comparison, whether or not the user exists.
        boolean passwordMatches = passwordEncoder.matches(request.password(), user.map(AppUserEntity::getPasswordHash).orElse(dummyHash));
        if (user.isEmpty() || !passwordMatches || !user.get().isEnabled()) {
            limiter.recordFailure(clientIp, username);
            log.info("Failed login for username '{}' from {}", username, clientIp);
            throw new ApiException(ErrorCode.UNAUTHORIZED);
        }
        limiter.recordSuccess(clientIp, username);
        return new LoginResponseV1(issueToken(user.get()), "Bearer", properties.jwtTtl().toSeconds());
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
