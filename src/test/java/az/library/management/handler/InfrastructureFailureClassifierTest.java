package az.library.management.handler;

import az.library.management.exceptions.ErrorCode;
import jakarta.persistence.PersistenceException;
import jakarta.persistence.RollbackException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.UnexpectedRollbackException;

import java.lang.reflect.Constructor;
import java.sql.BatchUpdateException;
import java.sql.SQLException;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Verilənlər bazası xətalarının (SQLState) düzgün təsnif olunduğunu yoxlayan unit test: təkrar cəhd oluna bilən
 * xətalar 503, qalanları 500 olmalıdır.
 */
class InfrastructureFailureClassifierTest {

    /** Outer wrappers that reach the controller in practice, depending on which bean threw. */
    static Stream<Function<Throwable, RuntimeException>> wrappers() {
        return Stream.of(
                t -> new JpaSystemException(new RuntimeException("wrapped", t)),
                t -> new TransactionSystemException("Could not commit JPA transaction", t),
                t -> new TransactionSystemException("Could not commit", new RollbackException("rb", t)),
                t -> new UnexpectedRollbackException("rolled back", t),
                t -> new DataIntegrityViolationException("dive", t),
                t -> new PersistenceException("raw JPA, untranslated", t),
                t -> new org.hibernate.exception.GenericJDBCException("raw hibernate", sqlCause(t)),
                t -> new InvalidDataAccessApiUsageException("x", t),
                t -> new IllegalStateException("x", t));
    }

    static Stream<Arguments> stateCases() {
        Stream<Arguments> states = Stream.of(
                Arguments.of("55P03", Optional.of(ErrorCode.CONCURRENCY_TIMEOUT)),
                Arguments.of("40P01", Optional.of(ErrorCode.CONCURRENCY_TIMEOUT)),
                Arguments.of("40001", Optional.of(ErrorCode.CONCURRENCY_TIMEOUT)),
                Arguments.of("57014", Optional.of(ErrorCode.CONCURRENCY_TIMEOUT)),
                Arguments.of("08000", Optional.of(ErrorCode.DATABASE_UNAVAILABLE)),
                Arguments.of("08001", Optional.of(ErrorCode.DATABASE_UNAVAILABLE)),
                Arguments.of("08006", Optional.of(ErrorCode.DATABASE_UNAVAILABLE)),
                Arguments.of("57P01", Optional.of(ErrorCode.DATABASE_UNAVAILABLE)),
                Arguments.of("53300", Optional.of(ErrorCode.DATABASE_UNAVAILABLE)),
                Arguments.of("23505", Optional.empty()),
                Arguments.of("23514", Optional.empty()),
                Arguments.of("23503", Optional.empty()),
                Arguments.of("25P02", Optional.empty()),
                Arguments.of("42P01", Optional.empty()),
                Arguments.of("XX000", Optional.empty()));
        return states.flatMap(a -> wrappers().map(w -> Arguments.of(a.get()[0], a.get()[1], w)));
    }

    @ParameterizedTest(name = "[{index}] SQLState {0} -> {1}")
    @MethodSource("stateCases")
    void sqlStateAnywhereInTheChainDecides(String state, Optional<ErrorCode> expected,
                                           Function<Throwable, RuntimeException> wrapper) {
        assertThat(InfrastructureFailureClassifier.classify(wrapper.apply(new SQLException("db", state))))
                .isEqualTo(expected);
    }

    @Test
    void postgresDriverExceptionIsRecognised() throws Exception {
        SQLException psql = psqlException("40P01");
        assertThat(InfrastructureFailureClassifier.classify(new JpaSystemException(new RuntimeException(psql))))
                .contains(ErrorCode.CONCURRENCY_TIMEOUT);
        assertThat(InfrastructureFailureClassifier.classify(
                new TransactionSystemException("commit", psqlException("23514"))))
                .isEmpty();
    }

    @Test
    void hibernateJdbcExceptionSqlStateIsRead() {
        var lock = new org.hibernate.exception.LockTimeoutException("lock", new SQLException("x", "55P03"), "select 1");
        assertThat(InfrastructureFailureClassifier.classify(new TransactionSystemException("tx", lock)))
                .contains(ErrorCode.CONCURRENCY_TIMEOUT);
    }

    @Test
    void sqlNextExceptionChainIsInspected() {
        BatchUpdateException batch = new BatchUpdateException("batch", "XX000", new int[0]);
        batch.setNextException(new SQLException("deadlock", "40P01"));
        assertThat(InfrastructureFailureClassifier.classify(new JpaSystemException(new RuntimeException(batch))))
                .contains(ErrorCode.CONCURRENCY_TIMEOUT);
    }

    @Test
    void retryableStateBeatsIntegrityStateAndTypeRules() {
        // Precedence is fixed: concurrency SQLState > unavailable SQLState > integrity SQLState (500) > types.
        SQLException integrity = new SQLException("dup", "23505");
        integrity.setNextException(new SQLException("deadlock", "40P01"));
        assertThat(InfrastructureFailureClassifier.classify(new DataIntegrityViolationException("x", integrity)))
                .contains(ErrorCode.CONCURRENCY_TIMEOUT);

        // An integrity SQLState under a lock-typed wrapper stays 500: SQLState outranks type rules.
        assertThat(InfrastructureFailureClassifier.classify(
                new CannotAcquireLockException("odd", new SQLException("dup", "23505"))))
                .isEmpty();
    }

    @Test
    void typeRulesApplyWhenNoSqlStateIsPresent() {
        assertThat(InfrastructureFailureClassifier.classify(new CannotAcquireLockException("lock")))
                .contains(ErrorCode.CONCURRENCY_TIMEOUT);
        assertThat(InfrastructureFailureClassifier.classify(
                new TransactionSystemException("tx", new jakarta.persistence.LockTimeoutException("lock"))))
                .contains(ErrorCode.CONCURRENCY_TIMEOUT);
        assertThat(InfrastructureFailureClassifier.classify(new IllegalStateException("bug"))).isEmpty();
        assertThat(InfrastructureFailureClassifier.classify(null)).isEmpty();
    }

    @Test
    void cyclicCauseChainTerminates() {
        CyclicException a = new CyclicException("a");
        CyclicException b = new CyclicException("b");
        a.cause = b;
        b.cause = a;
        assertThat(InfrastructureFailureClassifier.classify(a)).isEmpty();
    }

    private static SQLException sqlCause(Throwable t) {
        return t instanceof SQLException sql ? sql : new SQLException("wrapper", null, t);
    }

    /** Builds a real org.postgresql PSQLException via reflection (the driver is runtime-only). */
    private static SQLException psqlException(String state) throws Exception {
        Class<?> serverErrorMessage;
        Class<?> psqlException;
        try {
            serverErrorMessage = Class.forName("org.postgresql.util.ServerErrorMessage");
            psqlException = Class.forName("org.postgresql.util.PSQLException");
        } catch (ClassNotFoundException e) {
            assumeTrue(false, "PostgreSQL driver not on the test runtime classpath");
            throw e;
        }
        Object message = serverErrorMessage.getConstructor(String.class)
                .newInstance("SERROR\0C" + state + "\0Mtest failure\0");
        Constructor<?> ctor = psqlException.getConstructor(serverErrorMessage);
        SQLException ex = (SQLException) ctor.newInstance(message);
        assertThat(ex.getSQLState()).isEqualTo(state);
        return ex;
    }

    private static final class CyclicException extends RuntimeException {
        private Throwable cause;

        CyclicException(String message) {
            super(message);
        }

        @Override
        public synchronized Throwable getCause() {
            return cause;
        }
    }
}
