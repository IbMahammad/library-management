package az.library.management.model.entity;

import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.model.enums.LoanStatus;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Unit test: the entity methods that change stock and loan status check their own rules. */
class EntityRulesTest {

    private static BookEntity book(int totalCopies) {
        return new BookEntity("T", Set.of(new AuthorEntity("A", Instant.EPOCH)), null, totalCopies, Instant.EPOCH);
    }

    private static ErrorCode codeOf(Throwable e) {
        return ((ApiException) e).getErrorCode();
    }

    @Test
    void theLastCopyCanBeTakenOnceAndReturnedOnce() {
        BookEntity book = book(1);

        book.takeOneCopy();
        assertThat(book.getAvailableCopies()).isZero();
        assertThatThrownBy(book::takeOneCopy).extracting(EntityRulesTest::codeOf).isEqualTo(ErrorCode.BOOK_UNAVAILABLE);

        book.returnOneCopy();
        assertThat(book.getAvailableCopies()).isEqualTo(1);
        assertThatThrownBy(book::returnOneCopy).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void addingStopsAtTheLimitAndWithdrawingTakesOnlyShelfCopies() {
        BookEntity book = book(BookEntity.MAX_TOTAL_COPIES - 1);
        book.addCopies(1);
        assertThat(book.getTotalCopies()).isEqualTo(BookEntity.MAX_TOTAL_COPIES);
        assertThatThrownBy(() -> book.addCopies(1))
                .extracting(EntityRulesTest::codeOf).isEqualTo(ErrorCode.TOTAL_COPIES_LIMIT_EXCEEDED);

        BookEntity small = book(2);
        small.takeOneCopy();
        assertThatThrownBy(() -> small.withdrawCopies(2))
                .extracting(EntityRulesTest::codeOf).isEqualTo(ErrorCode.NOT_ENOUGH_AVAILABLE_COPIES);
        small.withdrawCopies(1);
        assertThat(small.getTotalCopies()).isEqualTo(1);
        assertThat(small.getAvailableCopies()).isZero();
    }

    @Test
    void aLoanCanBeReturnedOnlyOnceAndKeepsItsFirstReturnDate() {
        LoanEntity loan = new LoanEntity(book(1), new MemberEntity("M", "m@x.az", Instant.EPOCH),
                LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 15), Instant.EPOCH);

        loan.markReturned(LocalDate.of(2026, 11, 3));

        assertThat(loan.getStatus()).isEqualTo(LoanStatus.RETURNED);
        assertThatThrownBy(() -> loan.markReturned(LocalDate.of(2026, 11, 5)))
                .extracting(EntityRulesTest::codeOf).isEqualTo(ErrorCode.LOAN_ALREADY_RETURNED);
        assertThat(loan.getReturnDate()).isEqualTo(LocalDate.of(2026, 11, 3));
    }
}
