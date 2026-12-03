package az.library.management.service;

import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.model.entity.AppUserEntity;
import az.library.management.model.enums.UserRole;
import az.library.management.model.request.LoginRequest;
import az.library.management.model.response.LoginResponse;
import az.library.management.repository.AppUserRepository;
import az.library.management.security.LoginAttemptLimiter;
import az.library.management.security.SecurityConfig;
import az.library.management.security.SecurityProperties;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;

import javax.crypto.SecretKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit test for AuthService: token contents, identical failures, the BCrypt check for unknown users and the login
 * limit.
 */
class AuthServiceTest {

    private static final SecurityProperties PROPERTIES = new SecurityProperties(
            "unit-test-secret-0123456789-abcdefghij", Duration.ofHours(1), 5, Duration.ofMinutes(15));

    private final SecurityConfig config = new SecurityConfig();
    private final SecretKey key = config.jwtSigningKey(PROPERTIES);
    private final JwtDecoder decoder = config.jwtDecoder(key);
    // Strength 4 keeps the test fast; the application uses 12.
    private final PasswordEncoder encoder = spy(new BCryptPasswordEncoder(4));
    private final AppUserRepository repository = mock(AppUserRepository.class);
    private final AuthService service = new AuthService(repository, encoder, config.jwtEncoder(key),
            new LoginAttemptLimiter(PROPERTIES, Clock.systemUTC()), PROPERTIES,
            Clock.fixed(Instant.now(), ZoneOffset.UTC));

    private AppUserEntity user(String username, UserRole role, Long memberId, boolean enabled) {
        AppUserEntity user = mock(AppUserEntity.class);
        when(user.getUsername()).thenReturn(username);
        when(user.getPasswordHash()).thenReturn(new BCryptPasswordEncoder(4).encode("Secret123!"));
        when(user.getRole()).thenReturn(role);
        when(user.getMemberId()).thenReturn(memberId);
        when(user.isEnabled()).thenReturn(enabled);
        return user;
    }

    @Test
    void successfulLoginIssuesATokenWithRoleAndMemberId() {
        AppUserEntity aysel = user("aysel", UserRole.MEMBER, 7L, true);
        when(repository.findByUsername("aysel")).thenReturn(Optional.of(aysel));

        LoginResponse response = service.login(new LoginRequest(" AYSEL ", "Secret123!"), "1.2.3.4");

        assertThat(response.tokenType()).isEqualTo("Bearer");
        assertThat(response.expiresIn()).isEqualTo(3600);
        Jwt jwt = decoder.decode(response.accessToken());
        assertThat(jwt.getSubject()).isEqualTo("aysel");
        assertThat(jwt.getClaimAsString("role")).isEqualTo("MEMBER");
        assertThat(((Number) jwt.getClaim("memberId")).longValue()).isEqualTo(7L);
    }

    @Test
    void wrongPasswordUnknownUserAndDisabledUserFailTheSameWay() {
        AppUserEntity aysel = user("aysel", UserRole.MEMBER, 7L, true);
        AppUserEntity disabled = user("off", UserRole.MEMBER, 8L, false);
        when(repository.findByUsername("aysel")).thenReturn(Optional.of(aysel));
        when(repository.findByUsername("off")).thenReturn(Optional.of(disabled));

        for (LoginRequest request : List.of(new LoginRequest("aysel", "wrong"),
                new LoginRequest("nobody", "Secret123!"), new LoginRequest("off", "Secret123!"))) {
            assertThatThrownBy(() -> service.login(request, "1.2.3.4"))
                    .isInstanceOf(ApiException.class)
                    .extracting(e -> ((ApiException) e).getErrorCode()).isEqualTo(ErrorCode.UNAUTHORIZED);
        }
        // One BCrypt comparison per attempt, also for the unknown user (against a dummy hash).
        verify(encoder, times(3)).matches(anyString(), anyString());
    }

    @Test
    void aPasswordLongerThan72BytesIsAFailedLoginNotAServerError() {
        AppUserEntity aysel = user("aysel", UserRole.MEMBER, 7L, true);
        when(repository.findByUsername("aysel")).thenReturn(Optional.of(aysel));
        // 40 characters, but 80 bytes in UTF-8: BCrypt would throw for it.
        String longPassword = "ə".repeat(40);

        assertThatThrownBy(() -> service.login(new LoginRequest("aysel", longPassword), "1.2.3.4"))
                .extracting(e -> ((ApiException) e).getErrorCode()).isEqualTo(ErrorCode.UNAUTHORIZED);
        verify(encoder, never()).matches(anyString(), anyString());
    }

    @Test
    void longPasswordFailuresCountTowardsTheLoginLimit() {
        AppUserEntity aysel = user("aysel", UserRole.MEMBER, 7L, true);
        when(repository.findByUsername("aysel")).thenReturn(Optional.of(aysel));
        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> service.login(new LoginRequest("aysel", "ə".repeat(40)), "1.2.3.4"));
        }

        assertThatThrownBy(() -> service.login(new LoginRequest("aysel", "Secret123!"), "1.2.3.4"))
                .extracting(e -> ((ApiException) e).getErrorCode()).isEqualTo(ErrorCode.TOO_MANY_ATTEMPTS);
    }

    @Test
    void theSixthAttemptAfterFiveFailuresIsTooManyAttemptsEvenWithTheRightPassword() {
        AppUserEntity aysel = user("aysel", UserRole.MEMBER, 7L, true);
        when(repository.findByUsername("aysel")).thenReturn(Optional.of(aysel));
        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> service.login(new LoginRequest("aysel", "wrong"), "1.2.3.4"));
        }

        assertThatThrownBy(() -> service.login(new LoginRequest("aysel", "Secret123!"), "1.2.3.4"))
                .extracting(e -> ((ApiException) e).getErrorCode()).isEqualTo(ErrorCode.TOO_MANY_ATTEMPTS);
        assertThat(service.login(new LoginRequest("aysel", "Secret123!"), "5.6.7.8").accessToken()).isNotBlank();
    }

    @Test
    void aMissingOrShortSecretStopsTheApplication() {
        assertThatThrownBy(() -> new SecurityProperties(null, Duration.ofHours(1), 5, Duration.ofMinutes(15)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("JWT_SECRET");
        assertThatThrownBy(() -> new SecurityProperties("x".repeat(31), Duration.ofHours(1), 5, Duration.ofMinutes(15)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void passwordIsNeverPrinted() {
        assertThat(new LoginRequest("aysel", "Secret123!").toString()).doesNotContain("Secret123!");
    }
}
