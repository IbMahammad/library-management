package az.library.management.security;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Slows down password guessing: after {@code maxLoginFailures} failed logins for the same client IP and username
 * within {@code loginFailureWindow}, further attempts are refused until the window has passed.
 *
 * <p>In memory and per application instance, which is enough for a single local instance; several instances would
 * need a shared store (e.g. a database table).
 */
@Component
public class LoginAttemptLimiter {

    private static final int MAX_TRACKED_KEYS = 10_000;

    private final Map<String, Failures> failures = new ConcurrentHashMap<>();
    private final SecurityProperties properties;
    private final Clock clock;

    public LoginAttemptLimiter(SecurityProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    /** Failed attempts of one key within one window. */
    private record Failures(int count, Instant windowStart) {
    }

    public boolean isBlocked(String clientIp, String username) {
        Failures current = failures.get(key(clientIp, username));
        return current != null && !expired(current) && current.count() >= properties.maxLoginFailures();
    }

    public void recordFailure(String clientIp, String username) {
        if (failures.size() > MAX_TRACKED_KEYS) {
            failures.values().removeIf(this::expired);
        }
        failures.merge(key(clientIp, username), new Failures(1, clock.instant()),
                (old, first) -> expired(old) ? first : new Failures(old.count() + 1, old.windowStart()));
    }

    public void recordSuccess(String clientIp, String username) {
        failures.remove(key(clientIp, username));
    }

    private boolean expired(Failures entry) {
        return !clock.instant().isBefore(entry.windowStart().plus(properties.loginFailureWindow()));
    }

    private static String key(String clientIp, String username) {
        return clientIp + "|" + username;
    }
}
