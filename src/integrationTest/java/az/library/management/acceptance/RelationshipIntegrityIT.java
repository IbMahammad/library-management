package az.library.management.acceptance;

import az.library.management.repository.BooksRepository;
import az.library.management.repository.MembersRepository;
import az.library.management.support.AbstractAcceptanceIT;
import az.library.management.support.Db.LoanRow;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import az.library.management.exceptions.CommitFailedException;
import org.springframework.dao.DataIntegrityViolationException;

import java.sql.Date;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Relationship integrity: unknown references are rejected by the API (404) and by the database (FK); books and
 * members with loan history cannot be deleted, neither by raw SQL (FK RESTRICT) nor through the JPA repositories.
 */
class RelationshipIntegrityIT extends AbstractAcceptanceIT {

    @Autowired
    private BooksRepository bookRepository;
    @Autowired
    private MembersRepository memberRepository;

    /** The Java limit and the schema backstop must agree, or the free-slot query and the CHECK would disagree. */
    @Test
    void maxActiveLoansConstantMatchesTheSlotRangeCheckConstraint() {
        List<String> definition = db.queryStrings(
                "SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conname = 'ck_loan_active_slot_range'");
        assertThat(definition).hasSize(1);
        java.util.regex.Matcher upper = java.util.regex.Pattern.compile("active_slot <= (\\d+)").matcher(definition.getFirst());
        java.util.regex.Matcher lower = java.util.regex.Pattern.compile("active_slot >= (\\d+)").matcher(definition.getFirst());
        assertThat(upper.find()).as("upper bound in %s", definition).isTrue();
        assertThat(lower.find()).as("lower bound in %s", definition).isTrue();
        assertThat(Integer.parseInt(upper.group(1))).isEqualTo(az.library.management.model.entity.LoansEntity.MAX_ACTIVE_LOANS);
        assertThat(Integer.parseInt(lower.group(1))).isEqualTo(1);
    }

    @Test
    void databaseRejectsALoanReferencingAMissingBookOrMember() {
        long book = db.book(1);
        long member = db.member();
        String insert = "INSERT INTO loan (book_id, member_id, status, active_slot, borrow_date) VALUES (?, ?, 'ACTIVE', 1, ?)";
        Date date = Date.valueOf(LocalDate.of(2026, 1, 1));

        SQLException missingBook = db.executeExpectingFailure(insert, 999_999L, member, date);
        SQLException missingMember = db.executeExpectingFailure(insert, book, 999_999L, date);

        assertThat((Object) missingBook).isNotNull();
        assertThat(missingBook.getSQLState()).isEqualTo("23503");
        assertThat(missingBook.getMessage()).contains("fk_loan_book");
        assertThat((Object) missingMember).isNotNull();
        assertThat(missingMember.getSQLState()).isEqualTo("23503");
        assertThat(missingMember.getMessage()).contains("fk_loan_member");
        assertThat(db.loans()).isEmpty();
    }

    @Test
    void databaseRejectsDeletingABookOrMemberWithLoanHistory() {
        long book = db.book(2);
        long member = db.member();
        long active = db.activeLoan(book, member, 1);
        long returned = db.returnedLoan(book, member, 2);
        List<LoanRow> before = db.loans();

        SQLException deleteBook = db.executeExpectingFailure("DELETE FROM book WHERE id = ?", book);
        SQLException deleteMember = db.executeExpectingFailure("DELETE FROM member WHERE id = ?", member);

        // FK ON DELETE RESTRICT; class 23 (integrity constraint violation), 23001 restrict_violation or 23503.
        assertThat((Object) deleteBook).isNotNull();
        assertThat(deleteBook.getSQLState()).startsWith("23");
        assertThat(deleteBook.getMessage()).contains("fk_loan_book");
        assertThat((Object) deleteMember).isNotNull();
        assertThat(deleteMember.getSQLState()).startsWith("23");
        assertThat(deleteMember.getMessage()).contains("fk_loan_member");
        assertThat(db.loans()).isEqualTo(before).extracting(LoanRow::id).containsExactly(active, returned);
        assertThat(db.bookRow(book)).isNotNull();
    }

    @Test
    void jpaRepositoryDeleteOfABookWithLoanHistoryIsRejected() {
        long book = db.book(1);
        long member = db.member();
        db.returnedLoan(book, member, 1);
        List<LoanRow> before = db.loans();

        // The FK violation surfaces during the commit-time flush, so it arrives tagged as a commit failure
        // (TransactionConfig, mapped to HTTP 500); the integrity violation is its cause.
        assertThatThrownBy(() -> bookRepository.deleteById(book))
                .isInstanceOf(CommitFailedException.class)
                .hasCauseInstanceOf(DataIntegrityViolationException.class);

        assertThat(db.bookRow(book)).isNotNull();
        assertThat(db.loans()).isEqualTo(before);
    }

    @Test
    void jpaRepositoryDeleteOfAMemberWithLoanHistoryIsRejected() {
        long book = db.book(1);
        long member = db.member();
        db.activeLoan(book, member, 1);
        List<LoanRow> before = db.loans();

        // The FK violation surfaces during the commit-time flush, so it arrives tagged as a commit failure
        // (TransactionConfig, mapped to HTTP 500); the integrity violation is its cause.
        assertThatThrownBy(() -> memberRepository.deleteById(member))
                .isInstanceOf(CommitFailedException.class)
                .hasCauseInstanceOf(DataIntegrityViolationException.class);

        assertThat(db.countRows("member")).isEqualTo(1);
        assertThat(db.loans()).isEqualTo(before);
    }

    @Test
    void databaseRejectsAFourthActiveLoanAndAnOutOfRangeSlot() {
        long member = db.member();
        db.activeLoan(db.book(1), member, 1);
        db.activeLoan(db.book(1), member, 2);
        db.activeLoan(db.book(1), member, 3);
        long book = db.book(1);
        String insert = "INSERT INTO loan (book_id, member_id, status, active_slot, borrow_date) VALUES (?, ?, 'ACTIVE', ?, ?)";
        Date date = Date.valueOf(LocalDate.of(2026, 1, 1));

        SQLException duplicateSlot = db.executeExpectingFailure(insert, book, member, 1, date);
        SQLException slotFour = db.executeExpectingFailure(insert, book, member, 4, date);

        assertThat((Object) duplicateSlot).isNotNull();
        assertThat(duplicateSlot.getSQLState()).isEqualTo("23505");
        assertThat((Object) slotFour).isNotNull();
        assertThat(slotFour.getSQLState()).isEqualTo("23514");
        assertThat(db.countActiveLoans(member)).isEqualTo(3);
    }
}
