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
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.SecretKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit test for AuthService: token contents, identical failures, the BCrypt check for unknown users, the login limit
 * under parallel requests, and no database transaction around the password check.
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

    /**
     * 10 wrong passwords for the same user at the same moment: only 5 may reach the password check, the other 5 get
     * 429. The latch counts every request that is "decided": it reached the password check, or it was refused with
     * 429. The password check waits until all 10 are decided, so all requests really overlap (as they do with a slow
     * BCrypt check of 250 ms).
     */
    @Test
    void parallelWrongPasswordsCannotGetPastTheLoginLimit() throws Exception {
        int requests = 10;
        CountDownLatch everyRequestDecided = new CountDownLatch(requests);
        AtomicInteger passwordChecks = new AtomicInteger();
        PasswordEncoder slowEncoder = new PasswordEncoder() {
            @Override
            public String encode(CharSequence rawPassword) {
                return "not-a-real-hash";
            }

            @Override
            public boolean matches(CharSequence rawPassword, String encodedPassword) {
                passwordChecks.incrementAndGet();
                everyRequestDecided.countDown();
                awaitQuietly(everyRequestDecided);
                return false;
            }
        };
        AuthService slowService = new AuthService(repository, slowEncoder, config.jwtEncoder(key),
                new LoginAttemptLimiter(PROPERTIES, Clock.systemUTC()), PROPERTIES, Clock.systemUTC());

        ExecutorService pool = Executors.newFixedThreadPool(requests);
        try {
            List<Future<ErrorCode>> results = new ArrayList<>();
            for (int i = 0; i < requests; i++) {
                results.add(pool.submit(() -> wrongPasswordLogin(slowService, everyRequestDecided)));
            }
            List<ErrorCode> codes = new ArrayList<>();
            for (Future<ErrorCode> result : results) {
                codes.add(result.get(30, TimeUnit.SECONDS));
            }

            assertThat(passwordChecks.get()).as("password checks").isEqualTo(5);
            assertThat(codes).filteredOn(code -> code == ErrorCode.TOO_MANY_ATTEMPTS).hasSize(5);
            assertThat(codes).filteredOn(code -> code == ErrorCode.UNAUTHORIZED).hasSize(5);
        } finally {
            pool.shutdownNow();
        }
    }

    /** Returns the error code of a login with a wrong password; a refused (429) request counts as decided. */
    private static ErrorCode wrongPasswordLogin(AuthService service, CountDownLatch everyRequestDecided) {
        try {
            service.login(new LoginRequest("librarian", "guess"), "1.2.3.4");
            return null;
        } catch (ApiException e) {
            if (e.getErrorCode() == ErrorCode.TOO_MANY_ATTEMPTS) {
                everyRequestDecided.countDown();
            }
            return e.getErrorCode();
        }
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * The slow BCrypt check must not run inside a database transaction: a transaction keeps a pool connection busy
     * until it ends, so a few parallel logins would take every connection and other requests would get 503.
     */
    @Test
    void loginDoesNotHoldADatabaseTransactionDuringThePasswordCheck() {
        PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.register(TransactionsEnabled.class);
            context.registerBean(PlatformTransactionManager.class, () -> transactionManager);
            context.registerBean(AuthService.class, () -> service);
            context.registerBean(TransactionalProbe.class);
            context.refresh();
            // Control: in this context a @Transactional method really does start a transaction.
            context.getBean(TransactionalProbe.class).run();
            verify(transactionManager).getTransaction(any());
            clearInvocations(transactionManager);
            AppUserEntity aysel = user("aysel", UserRole.MEMBER, 7L, true);
            when(repository.findByUsername("aysel")).thenReturn(Optional.of(aysel));

            context.getBean(AuthService.class).login(new LoginRequest("aysel", "Secret123!"), "1.2.3.4");
        }

        verifyNoInteractions(transactionManager);
    }

    /** Turns @Transactional on, as in the application, for the small context above. */
    @Configuration
    @EnableTransactionManagement
    static class TransactionsEnabled {
    }

    /** A bean with one @Transactional method: proves that the small context above starts transactions. */
    static class TransactionalProbe {
        @Transactional
        public void run() {
        }
    }
}
