package az.library.management.handler;

import az.library.management.exceptions.CommitFailedException;
import az.library.management.exceptions.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;
import org.springframework.dao.DataIntegrityViolationException;

import static org.assertj.core.api.Assertions.assertThat;

/** Unit test for GlobalExceptionHandler.classify: SQLState and constraint name decide the error code. */
class DatabaseErrorClassificationTest {

    /** A PostgreSQL error as the driver builds it from the server's fields (C = SQLState, n = constraint). */
    private static DataIntegrityViolationException violation(String sqlState, String constraint) {
        ServerErrorMessage fields = new ServerErrorMessage("SERROR\0C" + sqlState + "\0Mviolation\0n" + constraint + "\0");
        return new DataIntegrityViolationException("could not execute statement", new PSQLException(fields));
    }

    @ParameterizedTest
    @CsvSource({
            "23505, uq_book_isbn,                  BOOK_ISBN_ALREADY_EXISTS",
            "23505, uq_member_email,               MEMBER_EMAIL_ALREADY_EXISTS",
            "23503, fk_loan_book,                  BOOK_HAS_HISTORY",
            "23503, fk_book_stock_adjustment_book, BOOK_HAS_HISTORY",
            "23503, fk_loan_member,                MEMBER_HAS_HISTORY",
            "23505, uq_author_full_name,           AUTHOR_ALREADY_EXISTS",
            "23503, fk_book_author_author,         AUTHOR_HAS_BOOKS",
            "23503, fk_book_author_book,           INTERNAL_ERROR",
            "23505, uq_something_else,             INTERNAL_ERROR",
            "23514, ck_book_available_copies_le_total, INTERNAL_ERROR"})
    void integrityViolationsMapByConstraintName(String sqlState, String constraint, ErrorCode expected) {
        assertThat(GlobalExceptionHandler.classify(violation(sqlState, constraint))).isEqualTo(expected);
    }

    @Test
    void aConflictRaisedDuringCommitIsStillA500BecauseTheOutcomeIsUnknown() {
        assertThat(GlobalExceptionHandler.classify(new CommitFailedException(violation("23505", "uq_book_isbn"))))
                .isEqualTo(ErrorCode.INTERNAL_ERROR);
    }
}
