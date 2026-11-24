package az.library.management.service;

import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;

import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** ConstraintViolations və RowCounts köməkçiləri üçün unit test. */
class ServiceHelpersTest {

    private static DataIntegrityViolationException violation(String constraint) {
        return new DataIntegrityViolationException("could not execute statement",
                new ConstraintViolationException("violation", new SQLException("x", "23505"), constraint));
    }

    @Test
    void namedConstraintIsFoundInTheCauseChainIgnoringCase() {
        assertThat(ConstraintViolations.isViolationOf(violation("uq_book_isbn"), "uq_book_isbn")).isTrue();
        assertThat(ConstraintViolations.isViolationOf(violation("UQ_BOOK_ISBN"), "uq_book_isbn")).isTrue();
        DataIntegrityViolationException wrapped = new DataIntegrityViolationException("outer",
                new RuntimeException("middle", violation("fk_loan_book")));
        assertThat(ConstraintViolations.isViolationOf(wrapped, "fk_loan_book")).isTrue();
    }

    @Test
    void otherOrUnnamedConstraintsDoNotMatch() {
        assertThat(ConstraintViolations.isViolationOf(violation("uq_member_email"), "uq_book_isbn")).isFalse();
        assertThat(ConstraintViolations.isViolationOf(violation(null), "uq_book_isbn")).isFalse();
        assertThat(ConstraintViolations.isViolationOf(new DataIntegrityViolationException("no cause"), "uq_book_isbn"))
                .isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"23001", "23503"})
    void referencedRowViolationIsDetectedBySqlStateWithoutAConstraintName(String sqlState) {
        DataIntegrityViolationException restrict = new DataIntegrityViolationException("outer",
                new ConstraintViolationException("violation", new SQLException("x", sqlState), null));
        assertThat(ConstraintViolations.isReferencedRowViolation(restrict)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"23505", "23514", "23502"})
    void otherIntegrityViolationsAreNotReferencedRowViolations(String sqlState) {
        DataIntegrityViolationException other = new DataIntegrityViolationException("outer",
                new ConstraintViolationException("violation", new SQLException("x", sqlState), "uq_x"));
        assertThat(ConstraintViolations.isReferencedRowViolation(other)).isFalse();
        assertThat(ConstraintViolations.isReferencedRowViolation(new DataIntegrityViolationException("no cause"))).isFalse();
    }

    @Test
    void exactlyOneUpdatedRowIsAccepted() {
        assertThatCode(() -> RowCounts.requireExactlyOne(1, "op")).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 2, -1})
    void anyOtherRowCountIsAnInvariantBreach(int rows) {
        assertThatThrownBy(() -> RowCounts.requireExactlyOne(rows, "delete book 1"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("delete book 1");
    }
}
