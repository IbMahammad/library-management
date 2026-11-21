package az.library.management.handler;

import az.library.management.exceptions.ErrorCode;
import az.library.management.exceptions.CommitFailedException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.orm.jpa.JpaSystemException;

import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Regression for review finding "commit-time connection loss reported as retryable 503" (silent-failure-hunter and
 * java-reviewer): whatever SQLState a commit failure carries, the outcome is unknown, so it must be a 500.
 */
class CommitFailureClassificationTest {

    @ParameterizedTest
    @ValueSource(strings = {"08006", "08003", "57P01", "55P03", "40P01", "40001", "57014", "23514"})
    void anyFailureDuringCommitIsAnInternalErrorNeverARetryable503(String sqlState) {
        SQLException cause = new SQLException("commit failed", sqlState);

        assertThat(InfrastructureFailureClassifier.classify(new CommitFailedException(cause))).isEmpty();
        assertThat(InfrastructureFailureClassifier.classify(
                new CommitFailedException(new JpaSystemException(new RuntimeException(cause))))).isEmpty();
        assertThat(InfrastructureFailureClassifier.classify(
                new CommitFailedException(new DataAccessResourceFailureException("lost", cause)))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"08006", "57P01"})
    void theSameFailureBeforeCommitStaysA503(String sqlState) {
        assertThat(InfrastructureFailureClassifier.classify(
                new JpaSystemException(new RuntimeException(new SQLException("lost", sqlState)))))
                .contains(ErrorCode.DATABASE_UNAVAILABLE);
    }
}
