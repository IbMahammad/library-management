package az.library.management.security;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

/**
 * Slows down password guessing: at most {@code maxLoginFailures} login attempts for the same client IP and username
 * within {@code loginFailureWindow}; further attempts are refused until the window has passed. A successful login
 * clears the count.
 *
 * <p>An attempt is counted BEFORE the password is checked, in one synchronized step. If it were counted after the slow
 * BCrypt check, many parallel requests could all pass the limit check while the count was still 0. The price: more
 * than {@code maxLoginFailures} logins of the same user from the same IP at the very same moment get 429 even when the
 * password is right, because a success clears the count only after its own check.
 *
 * <p>In memory and per application instance, which is enough for a single local instance; several instances would
 * need a shared store (e.g. a database table).
 */
@Component
public class LoginAttemptLimiter {

    private static final int MAX_TRACKED_KEYS = 10_000;

    // A plain HashMap is enough: every method that touches it is synchronized.
    private final Map<String, Attempts> attempts = new HashMap<>();
    private final SecurityProperties properties;
    private final Clock clock;

    public LoginAttemptLimiter(SecurityProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    /** Login attempts of one key within one window. */
    private record Attempts(int count, Instant windowStart) {
    }

    /**
     * Counts one attempt and returns true when it may go ahead, or returns false (and counts nothing) when the limit
     * is already reached.
     */
    public synchronized boolean tryAttempt(String clientIp, String username) {
        if (attempts.size() > MAX_TRACKED_KEYS) {
            attempts.values().removeIf(this::expired);
        }
        String key = key(clientIp, username);
        Attempts current = attempts.get(key);
        if (current == null || expired(current)) {
            attempts.put(key, new Attempts(1, clock.instant()));
            return true;
        }
        if (current.count() >= properties.maxLoginFailures()) {
            return false;
        }
        attempts.put(key, new Attempts(current.count() + 1, current.windowStart()));
        return true;
    }

    public synchronized void recordSuccess(String clientIp, String username) {
        attempts.remove(key(clientIp, username));
    }

    private boolean expired(Attempts entry) {
        return !clock.instant().isBefore(entry.windowStart().plus(properties.loginFailureWindow()));
    }

    private static String key(String clientIp, String username) {
        return clientIp + "|" + username;
    }
}
