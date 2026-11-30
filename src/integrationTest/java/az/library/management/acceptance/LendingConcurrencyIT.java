package az.library.management.acceptance;

import az.library.management.support.AbstractAcceptanceIT;
import az.library.management.support.ApiClient.Response;
import az.library.management.support.Db.BookRow;
import az.library.management.support.Workers;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Many requests at the same moment (a CyclicBarrier releases all threads together). The row locks taken by
 * LoanService (member, then book; loan, then book) must keep every business rule true.
 */
class LendingConcurrencyIT extends AbstractAcceptanceIT {

    /** (a) 16 members want the last copy at the same time: exactly one gets it, the stock never goes below 0. */
    @Test
    void concurrentBorrowsOfTheLastCopyNeverOversell() throws Exception {
        long book = db.book(1);
        List<Callable<Response>> requests = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            long member = db.member();
            requests.add(() -> api.borrow(book, member));
        }

        List<Response> responses = runTogether(requests);

        assertNoServerErrors(responses);
        assertThat(countStatus(responses, 201)).as("%s", responses).isEqualTo(1);
        for (Response response : responses) {
            if (response.status() != 201) {
                assertError(response, 409, "BOOK_UNAVAILABLE", BOOK_UNAVAILABLE_AZ);
            }
        }
        assertThat(db.loans()).hasSize(1);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 1, 0));
    }

    /** (b) A member with 2 active loans asks for 6 different books at once: only one more loan (limit 3). */
    @Test
    void concurrentBorrowsOfOneMemberNeverExceedTheLoanLimit() throws Exception {
        long member = db.member();
        db.activeLoan(db.book(1), member);
        db.activeLoan(db.book(1), member);
        List<Long> books = new ArrayList<>();
        List<Callable<Response>> requests = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            long book = db.book(1);
            books.add(book);
            requests.add(() -> api.borrow(book, member));
        }

        List<Response> responses = runTogether(requests);

        assertNoServerErrors(responses);
        assertThat(countStatus(responses, 201)).as("%s", responses).isEqualTo(1);
        for (Response response : responses) {
            if (response.status() != 201) {
                assertError(response, 409, "LOAN_LIMIT_REACHED", LOAN_LIMIT_REACHED_AZ);
            }
        }
        assertThat(db.countActiveLoans(member)).isEqualTo(3);
        long copiesLeft = 0;
        for (long book : books) {
            copiesLeft += db.availableCopies(book);
        }
        assertThat(copiesLeft).as("exactly one of the six books lost its copy").isEqualTo(5);
    }

    /** Two returns of the same loan at once: one succeeds, the other is 409, and the stock goes up by exactly one. */
    @Test
    void concurrentReturnsOfTheSameLoanPutTheCopyBackOnce() throws Exception {
        long book = db.book(2);
        long loan = db.activeLoan(book, db.member());

        List<Response> responses = runTogether(List.of(() -> api.returnLoan(loan), () -> api.returnLoan(loan)));

        assertNoServerErrors(responses);
        assertThat(countStatus(responses, 200)).as("%s", responses).isEqualTo(1);
        for (Response response : responses) {
            if (response.status() != 200) {
                assertError(response, 409, "LOAN_ALREADY_RETURNED", LOAN_ALREADY_RETURNED_AZ);
            }
        }
        assertThat(db.loan(loan).status()).isEqualTo("RETURNED");
        assertThat(db.bookRow(book)).as("stock went up by exactly one").isEqualTo(new BookRow(book, 2, 2));
    }

    /**
     * Why archive (like every edit) takes the book lock: a borrow is half done and holds the book row when an archive
     * starts. The archive must wait and then read the new stock; without the lock it would read the old
     * available_copies and write it back (Hibernate writes every column of a changed entity), losing the borrow.
     */
    @Test
    void archiveWaitsForARunningBorrowAndDoesNotWriteBackTheOldStock() throws Exception {
        long book = db.book(2);
        long member = db.member();
        try (Connection borrow = DATABASE.newConnection(); Workers workers = new Workers(1)) {
            borrow.setAutoCommit(false);
            // The borrow has locked the book (the same lock LoanService takes) but not yet taken the copy.
            execute(borrow, "SELECT id FROM book WHERE id = ? FOR NO KEY UPDATE", book);
            Future<Response> archive = workers.submit(() -> api.archiveBook(book));
            waitUntilARequestWaitsForALock();

            execute(borrow, "UPDATE book SET available_copies = available_copies - 1 WHERE id = ?", book);
            execute(borrow, "INSERT INTO loan (book_id, member_id, status, borrow_date, due_date) "
                    + "VALUES (?, ?, 'ACTIVE', DATE '2026-01-01', DATE '2026-01-15')", book, member);
            borrow.commit();

            assertThat(workers.results(List.of(archive)).getFirst().status()).isEqualTo(200);
        }
        assertThat(db.bookRow(book)).as("the borrow is kept").isEqualTo(new BookRow(book, 2, 1));
        assertThat(db.bookState(book).archived()).isTrue();
    }

    private static void execute(Connection connection, String sql, Object... params) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                statement.setObject(i + 1, params[i]);
            }
            statement.execute();
        }
    }

    /** Polls PostgreSQL until some session waits for a row lock (the archive request), at most 30 seconds. */
    private static void waitUntilARequestWaitsForALock() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (db.queryLong("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'") == 0) {
            assertThat(System.nanoTime()).as("a request waits for the lock within 30 s").isLessThan(deadline);
            Thread.sleep(10);
        }
    }

    /** Starts every request on its own thread and lets them all go at the same moment; results keep their order. */
    private static List<Response> runTogether(List<Callable<Response>> requests) throws Exception {
        CyclicBarrier start = new CyclicBarrier(requests.size());
        try (Workers workers = new Workers(requests.size())) {
            List<Future<Response>> futures = new ArrayList<>();
            for (Callable<Response> request : requests) {
                futures.add(workers.submit(() -> {
                    start.await(30, TimeUnit.SECONDS);
                    return request.call();
                }));
            }
            return workers.results(futures);
        }
    }
}
