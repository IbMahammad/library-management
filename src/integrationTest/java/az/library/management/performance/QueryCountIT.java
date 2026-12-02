package az.library.management.performance;

import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.model.enums.LoanStatus;
import az.library.management.model.enums.UserRole;
import az.library.management.model.response.BookResponse;
import az.library.management.model.response.LoanResponse;
import az.library.management.model.response.PageResponse;
import az.library.management.model.response.StockAdjustmentResponse;
import az.library.management.security.CurrentUser;
import az.library.management.service.BookService;
import az.library.management.service.LoanService;
import az.library.management.service.StockAdjustmentService;
import az.library.management.support.AbstractAcceptanceIT;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;

import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Counts the SQL statements each service read path sends, using Hibernate statistics (switched on only by the
 * "test" profile, see src/integrationTest/resources/application-test.yaml). The services are called directly, so the
 * count contains exactly the statements of one service method: one transaction, nothing from HTTP or security.
 *
 * <p>Page sizes are chosen so the page is full: then Spring Data also sends the count query, like on a big table.
 */
@ActiveProfiles("test")
class QueryCountIT extends AbstractAcceptanceIT {

    private static final CurrentUser LIBRARIAN = new CurrentUser("librarian", UserRole.LIBRARIAN, null);

    @Autowired
    private BookService bookService;

    @Autowired
    private LoanService loanService;

    @Autowired
    private StockAdjustmentService stockAdjustmentService;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    private Statistics statistics;

    @BeforeEach
    void statistics() {
        statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
    }

    /** Runs {@code call} and returns how many SQL statements it sent. */
    private long statementsOf(Runnable call) {
        statistics.clear();
        call.run();
        return statistics.getPrepareStatementCount();
    }

    private <T> T run(Supplier<T> call, long expectedStatements) {
        statistics.clear();
        T result = call.get();
        assertThat(statistics.getPrepareStatementCount()).as("SQL statements").isEqualTo(expectedStatements);
        return result;
    }

    // ------------------------------------------------------------------------------------------ books

    @Test
    void getBookLoadsTheBookAndItsAuthorsInOneStatement() {
        // Brian gets the SMALLER id but is linked to the book LAST, so only a real sort by id puts him first.
        long brian = db.author("Brian Herbert");
        long bookId = db.book("Dune", "Frank Herbert", null, 2, 2, false);
        db.linkAuthor(bookId, db.author("Kevin Anderson"));
        db.linkAuthor(bookId, brian);

        BookResponse book = run(() -> bookService.get(bookId, LIBRARIAN), 1);

        // Every author exactly once, sorted by id (the response is unchanged by the entity graph).
        assertThat(book.authors()).extracting(BookResponse.BookAuthor::fullName)
                .containsExactly("Brian Herbert", "Frank Herbert", "Kevin Anderson");
    }

    @Test
    void librarianStillGetsAnArchivedBookWithOneStatement() {
        long bookId = db.archivedBook(1);

        BookResponse book = run(() -> bookService.get(bookId, LIBRARIAN), 1);

        assertThat(book.archived()).isTrue();
        assertThat(book.authors()).hasSize(1);
    }

    @Test
    void unknownBookIsStill404WithOneStatement() {
        long statements = statementsOf(() -> assertThatThrownBy(() -> bookService.get(999_999, LIBRARIAN))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getErrorCode()).isEqualTo(ErrorCode.BOOK_NOT_FOUND));

        assertThat(statements).isEqualTo(1);
    }

    @Test
    void archivedBookIsStill404ForAMemberWithOneStatement() {
        long memberId = db.member();
        long bookId = db.archivedBook(1);
        CurrentUser member = new CurrentUser("member", UserRole.MEMBER, memberId);

        long statements = statementsOf(() -> assertThatThrownBy(() -> bookService.get(bookId, member))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getErrorCode()).isEqualTo(ErrorCode.BOOK_NOT_FOUND));

        assertThat(statements).isEqualTo(1);
    }

    /** Paged list: books, count, then the authors of the whole page in one batch (default_batch_fetch_size). */
    @Test
    void bookListUsesOneBatchQueryForTheAuthorsOfThePage() {
        for (int i = 1; i <= 3; i++) {
            db.book("Book " + i, "Author " + i, null, 1, 1, false);
        }

        PageResponse<BookResponse> page = run(() -> bookService.search(null, null, LIBRARIAN, PageRequest.of(0, 2)), 3);

        assertThat(page.totalElements()).isEqualTo(3);
        assertThat(page.content()).extracting(b -> b.authors().getFirst().fullName())
                .containsExactly("Author 1", "Author 2");
    }

    @Test
    void bookSearchUsesOneBatchQueryForTheAuthorsOfThePage() {
        for (int i = 1; i <= 3; i++) {
            db.book("Dune " + i, "Author " + i, null, 1, 1, false);
        }

        PageResponse<BookResponse> page = run(() -> bookService.search("dune", null, LIBRARIAN, PageRequest.of(0, 2)), 3);

        assertThat(page.totalElements()).isEqualTo(3);
        assertThat(page.content()).extracting(BookResponse::title).containsExactly("Dune 1", "Dune 2");
    }

    /** A write path that uses the lock query (rule R2: no entity graph there): lock, authors, update. */
    @Test
    void archiveKeepsTheLockQueryAndLoadsAuthorsSeparately() {
        long bookId = db.book(1);

        BookResponse book = run(() -> bookService.archive(bookId), 3);

        assertThat(book.archived()).isTrue();
        assertThat(book.authors()).hasSize(1);
    }

    // ------------------------------------------------------------------------------------------ loans

    /** Only the foreign keys of book and member are read (rule R3), so the loan alone is loaded. */
    @Test
    void getLoanIsOneStatement() {
        long loanId = db.activeLoan(db.book(1), db.member());

        LoanResponse loan = run(() -> loanService.get(loanId, LIBRARIAN), 1);

        assertThat(loan.status()).isEqualTo(LoanStatus.ACTIVE);
    }

    @Test
    void loanListIsTheLoansPlusTheCount() {
        long memberId = db.member();
        for (int i = 0; i < 3; i++) {
            db.returnedLoan(db.book(1), memberId);
        }

        PageResponse<LoanResponse> page = run(
                () -> loanService.list(memberId, null, false, LIBRARIAN, PageRequest.of(0, 2)), 2);

        assertThat(page.totalElements()).isEqualTo(3);
        assertThat(page.content()).allMatch(loan -> loan.memberId() == memberId);
    }

    // ------------------------------------------------------------------------------------------ stock history

    @Test
    void stockHistoryIsTheExistsCheckTheRowsAndTheCount() {
        long bookId = db.book(1);
        for (int i = 0; i < 3; i++) {
            db.stockAdjustment(bookId, "ADD", 1, "delivery " + i);
        }

        PageResponse<StockAdjustmentResponse> page = run(
                () -> stockAdjustmentService.listForBook(bookId, PageRequest.of(0, 2)), 3);

        assertThat(page.totalElements()).isEqualTo(3);
        assertThat(page.content()).allMatch(adjustment -> adjustment.bookId() == bookId);
    }
}
