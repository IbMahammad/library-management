package az.library.management.acceptance;

import az.library.management.support.AbstractAcceptanceIT;
import az.library.management.support.ApiClient.Response;
import az.library.management.support.AppInstance;
import az.library.management.support.Db.BookRow;
import az.library.management.support.Db.LoanRow;
import az.library.management.support.LockBlocker;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T7: lock_timeout is applied per physical connection (Hikari connection-init-sql), so it needs its own application
 * context: an {@link AppInstance} with {@code library.db.lock-timeout=300ms}. A borrow or return that cannot get its
 * row lock in time must answer 503 CONCURRENCY_TIMEOUT with Retry-After, never 409, and change nothing.
 */
class LockTimeoutIT extends AbstractAcceptanceIT {

    @Test
    void borrowBlockedOnTheBookRowTimesOutWith503AndChangesNothing() {
        long book = db.book(1);
        long member = db.member();

        try (AppInstance shortTimeout = AppInstance.start("--library.db.lock-timeout=300ms");
             LockBlocker blocker = new LockBlocker(DATABASE).lockBook(book)) {
            Response response = shortTimeout.api().borrow(book, member);

            assertProblem(response, 503, "CONCURRENCY_TIMEOUT",
                    "Resurs hazırda başqa əməliyyatla məşğuldur. Bir az sonra yenidən cəhd edin");
            assertThat(response.header("Retry-After")).isEqualTo("1");
            blocker.rollback();
        }

        assertThat(db.loans()).isEmpty();
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 1, 1));
    }

    @Test
    void borrowBlockedOnTheMemberRowTimesOutWith503() {
        long book = db.book(1);
        long member = db.member();

        try (AppInstance shortTimeout = AppInstance.start("--library.db.lock-timeout=300ms");
             LockBlocker blocker = new LockBlocker(DATABASE).lockMember(member)) {
            Response response = shortTimeout.api().post("/api/v1/loans",
                    "{\"bookId\":" + book + ",\"memberId\":" + member + "}", "en");

            assertProblem(response, 503, "CONCURRENCY_TIMEOUT", "The resource is busy with another operation. Please retry shortly");
            blocker.rollback();
        }

        assertThat(db.loans()).isEmpty();
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 1, 1));
    }

    @Test
    void returnBlockedOnTheBookRowTimesOutWith503AndChangesNothing() {
        long book = db.book(1);
        long loan = db.activeLoan(book, db.member(), 1);
        LoanRow before = db.loan(loan);

        try (AppInstance shortTimeout = AppInstance.start("--library.db.lock-timeout=300ms");
             LockBlocker blocker = new LockBlocker(DATABASE).lockBook(book)) {
            Response response = shortTimeout.api().returnLoan(loan);

            assertProblem(response, 503, "CONCURRENCY_TIMEOUT", null);
            assertThat(response.header("Retry-After")).isEqualTo("1");
            blocker.rollback();
        }

        assertThat(db.loan(loan)).as("loan UPDATE rolled back").isEqualTo(before);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 1, 0));
    }

    /** transactions.md section 6: without any override, application connections carry lock_timeout=2s (lowered from 5s after the security review), statement_timeout=15s. */
    @Test
    void productionDefaultsAreAppliedToEveryApplicationConnection() {
        try (AppInstance defaults = AppInstance.startWithProductionDefaults()) {
            JdbcTemplate jdbc = new JdbcTemplate(defaults.context().getBean(DataSource.class));
            assertThat(jdbc.queryForObject("SHOW lock_timeout", String.class)).isEqualTo("2s");
            assertThat(jdbc.queryForObject("SHOW statement_timeout", String.class)).isEqualTo("15s");
        }
    }
}
