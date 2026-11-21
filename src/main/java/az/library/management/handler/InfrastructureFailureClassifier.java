package az.library.management.handler;

import az.library.management.exceptions.ErrorCode;
import az.library.management.exceptions.CommitFailedException;
import org.hibernate.JDBCException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.transaction.CannotCreateTransactionException;

import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Decides whether an unexpected exception is a retryable infrastructure failure (503) or an internal error (500).
 *
 * <p>Classification looks at the <em>whole</em> cause chain, including {@link SQLException#getNextException()},
 * because translation to Spring types depends on which bean threw. For example, {@code EntityManager} calls outside
 * a {@code @Repository} are not translated, and commit failures arrive wrapped in {@code TransactionSystemException}
 * or {@code JpaSystemException}. The result depends only on the chain's contents, never on the outer type or on which
 * {@code @ExceptionHandler} Spring selected. Precedence, first match wins:
 * <ol>
 *   <li>A {@link CommitFailedException} anywhere in the chain (failure while COMMIT was running, outcome unknown)
 *       gives no classification, so the result is 500 INTERNAL_ERROR, whatever its SQLState.</li>
 *   <li>Any SQLState {@code 55P03} (lock_timeout), {@code 40P01} (deadlock), {@code 40001} (serialization failure) or
 *       {@code 57014} (statement_timeout / cancelled) gives {@link ErrorCode#CONCURRENCY_TIMEOUT}.</li>
 *   <li>Any SQLState of class {@code 08} (connection exception), {@code 53300} (too many connections) or
 *       {@code 57P01}/{@code 57P02}/{@code 57P03} (server shutting down, cannot connect now) gives
 *       {@link ErrorCode#DATABASE_UNAVAILABLE}.</li>
 *   <li>Any SQLState of class {@code 23} (integrity constraint violation) gives no classification, so the result is
 *       500 INTERNAL_ERROR. This is deliberate: business 409s come only from explicit {@link ApiException}s, and
 *       there is no global integrity-violation-to-409 mapping.</li>
 *   <li>Type rules, applied to every throwable in the chain: pessimistic-lock and query-timeout types (Spring, Jakarta
 *       Persistence, Hibernate) give {@code CONCURRENCY_TIMEOUT}. Connection, pool and resource failure types give
 *       {@code DATABASE_UNAVAILABLE}.</li>
 *   <li>Otherwise there is no classification, so the result is 500.</li>
 * </ol>
 */
public final class InfrastructureFailureClassifier {

    private static final Set<String> CONCURRENCY_STATES = Set.of("55P03", "40P01", "40001", "57014");
    private static final Set<String> UNAVAILABLE_STATES = Set.of("53300", "57P01", "57P02", "57P03");
    private static final int MAX_CHAIN = 64;

    private InfrastructureFailureClassifier() {
    }

    /** @return the 503 error code for a retryable infrastructure failure, or empty for "500 INTERNAL_ERROR" */
    public static Optional<ErrorCode> classify(Throwable failure) {
        Set<Throwable> chain = flatten(failure);
        // Rule 0: a failure during COMMIT has an unknown outcome; never advertise it as a retryable 503.
        if (chain.stream().anyMatch(t -> t instanceof CommitFailedException)) {
            return Optional.empty();
        }
        Set<String> states = new LinkedHashSet<>();
        for (Throwable t : chain) {
            String state = sqlState(t);
            if (state != null && !state.isBlank()) {
                states.add(state.trim().toUpperCase(Locale.ROOT));
            }
        }

        if (states.stream().anyMatch(CONCURRENCY_STATES::contains)) {
            return Optional.of(ErrorCode.CONCURRENCY_TIMEOUT);
        }
        if (states.stream().anyMatch(s -> s.startsWith("08") || UNAVAILABLE_STATES.contains(s))) {
            return Optional.of(ErrorCode.DATABASE_UNAVAILABLE);
        }
        if (states.stream().anyMatch(s -> s.startsWith("23"))) {
            return Optional.empty();
        }

        for (Throwable t : chain) {
            if (isConcurrencyType(t)) {
                return Optional.of(ErrorCode.CONCURRENCY_TIMEOUT);
            }
        }
        for (Throwable t : chain) {
            if (isUnavailableType(t)) {
                return Optional.of(ErrorCode.DATABASE_UNAVAILABLE);
            }
        }
        return Optional.empty();
    }

    private static boolean isConcurrencyType(Throwable t) {
        return t instanceof PessimisticLockingFailureException          // incl. CannotAcquireLockException, deadlock loser
                || t instanceof org.springframework.dao.QueryTimeoutException
                || t instanceof jakarta.persistence.LockTimeoutException
                || t instanceof jakarta.persistence.PessimisticLockException
                || t instanceof jakarta.persistence.QueryTimeoutException
                || t instanceof org.hibernate.PessimisticLockException   // incl. LockAcquisitionException, LockTimeoutException
                || t instanceof org.hibernate.QueryTimeoutException;
    }

    private static boolean isUnavailableType(Throwable t) {
        return t instanceof DataAccessResourceFailureException          // incl. CannotGetJdbcConnectionException
                || t instanceof CannotCreateTransactionException         // incl. Hikari pool exhaustion at transaction begin
                || t instanceof SQLTransientConnectionException          // Hikari "Connection is not available"
                || t instanceof org.hibernate.exception.JDBCConnectionException;
    }

    private static String sqlState(Throwable t) {
        if (t instanceof SQLException sql) {
            return sql.getSQLState();
        }
        if (t instanceof JDBCException jdbc) {
            return jdbc.getSQLState();
        }
        return null;
    }

    /** Cause chain plus SQLException "next" chains, cycle-safe and bounded, in outer-to-inner order. */
    private static Set<Throwable> flatten(Throwable root) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<Throwable> ordered = new LinkedHashSet<>();
        Deque<Throwable> queue = new ArrayDeque<>();
        if (root != null) {
            queue.add(root);
        }
        while (!queue.isEmpty() && ordered.size() < MAX_CHAIN) {
            Throwable t = queue.poll();
            if (!seen.add(t)) {
                continue;
            }
            ordered.add(t);
            if (t.getCause() != null) {
                queue.add(t.getCause());
            }
            if (t instanceof SQLException sql && sql.getNextException() != null) {
                queue.add(sql.getNextException());
            }
        }
        return ordered;
    }
}
