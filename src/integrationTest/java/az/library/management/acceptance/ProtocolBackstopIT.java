package az.library.management.acceptance;

import az.library.management.support.AbstractAcceptanceIT;
import az.library.management.support.ApiClient.Response;
import az.library.management.support.AppInstance;
import az.library.management.support.Db.BookRow;
import az.library.management.support.LockBlocker;
import az.library.management.support.Workers;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Lead-engineer tests for the residual risks named in the final advisor (Fable) review: claims in
 * docs/design/transactions.md that were backed by proof only.
 * <ul>
 *   <li>T13(a): a writer that BYPASSES the member lock cannot create a 4th ACTIVE loan; the slot index stops it and the
 *       app reports 500, never 201 or a fake success, and the stock decrement is rolled back.</li>
 *   <li>T6: a cross pattern over two books (borrows and returns that touch the books from different members and loans)
 *       completes without deadlock.</li>
 *   <li>Isolation pin: borrow/return keep READ COMMITTED semantics even when the pool default is REPEATABLE READ.</li>
 * </ul>
 */
class ProtocolBackstopIT extends AbstractAcceptanceIT {

    private static final String ROGUE_ACTIVE_LOAN = "INSERT INTO loan (book_id, member_id, status, active_slot, "
            + "borrow_date) VALUES (?, ?, 'ACTIVE', ?, DATE '2026-01-01')";
    private static final String ROGUE_DECREMENT =
            "UPDATE book SET available_copies = available_copies - 1 WHERE id = ? AND available_copies > 0";

    @Test
    void protocolBypassThatTakesTheLastSlotMakesTheAppBorrowFailWith500AndNoFourthLoan() throws Exception {
        long member = db.member();
        db.activeLoan(db.book(1), member, 1);
        db.activeLoan(db.book(1), member, 2);
        long rogueBook = db.book(1);
        long appBook = db.book(1);

        Response response;
        // The rogue writer inserts slot 3 WITHOUT taking the member lock and keeps its transaction open. The app's
        // borrow takes the member and book locks, cannot see the uncommitted slot 3, picks it, and its INSERT then
        // waits in the unique check of uq_loan_member_active_slot behind the rogue transaction.
        try (LockBlocker rogue = new LockBlocker(DATABASE); Workers workers = new Workers(1)) {
            assertThat(rogue.execute(ROGUE_DECREMENT, rogueBook)).isEqualTo(1);
            assertThat(rogue.execute(ROGUE_ACTIVE_LOAN, rogueBook, member, 3)).isEqualTo(1);
            Future<Response> borrow = workers.submit(() -> api.borrow(appBook, member));
            rogue.awaitWaiters(1, List.of(borrow));
            rogue.commit();
            response = workers.result(borrow);
        }

        // 23505 on the slot index -> 500 INTERNAL_ERROR: neither a success nor a business 409.
        assertServerError(response);
        assertThat(response.status()).isEqualTo(500);
        assertThat(response.code()).isEqualTo("INTERNAL_ERROR");
        assertThat(db.countActiveLoans(member)).isEqualTo(3);
        // The app's stock decrement was rolled back with its failed INSERT.
        assertThat(db.bookRow(appBook)).isEqualTo(new BookRow(appBook, 1, 1));
        assertThat(db.bookRow(rogueBook)).isEqualTo(new BookRow(rogueBook, 1, 0));
    }

    @Test
    void protocolBypassThatRollsBackLetsTheWaitingBorrowSucceed() throws Exception {
        long member = db.member();
        db.activeLoan(db.book(1), member, 1);
        db.activeLoan(db.book(1), member, 2);
        long rogueBook = db.book(1);
        long appBook = db.book(1);

        Response response;
        try (LockBlocker rogue = new LockBlocker(DATABASE); Workers workers = new Workers(1)) {
            rogue.execute(ROGUE_DECREMENT, rogueBook);
            rogue.execute(ROGUE_ACTIVE_LOAN, rogueBook, member, 3);
            Future<Response> borrow = workers.submit(() -> api.borrow(appBook, member));
            rogue.awaitWaiters(1, List.of(borrow));
            rogue.rollback();
            response = workers.result(borrow);
        }

        assertThat(response.status()).as(response.body()).isEqualTo(201);
        assertThat(db.countActiveLoans(member)).isEqualTo(3);
        assertThat(db.bookRow(appBook)).isEqualTo(new BookRow(appBook, 1, 0));
        assertThat(db.bookRow(rogueBook)).isEqualTo(new BookRow(rogueBook, 1, 1));
    }

    @Test
    void crossPatternOverTwoBooksCompletesWithoutDeadlock() throws Exception {
        long b1 = db.book(2);
        long b2 = db.book(2);
        long m1 = db.member();
        long m2 = db.member();
        long m3 = db.member();
        long loanM2OnB1 = db.activeLoan(b1, m2, 1);
        long loanM3OnB2 = db.activeLoan(b2, m3, 1);
        long deadlocksBefore = deadlocks();

        List<Response> responses;
        try (LockBlocker blocker = new LockBlocker(DATABASE).lockBook(b1).lockBook(b2); Workers workers = new Workers(6)) {
            List<Future<Response>> futures = new ArrayList<>();
            futures.add(workers.submit(() -> api.borrow(b1, m1)));          // holds m1, waits b1
            futures.add(workers.submit(() -> api.borrow(b2, m1)));          // waits m1 (behind the first)
            futures.add(workers.submit(() -> api.returnLoan(loanM2OnB1)));  // holds loan, waits b1
            futures.add(workers.submit(() -> api.returnLoan(loanM3OnB2)));  // holds loan, waits b2
            futures.add(workers.submit(() -> api.borrow(b1, m3)));          // holds m3, waits b1
            futures.add(workers.submit(() -> api.borrow(b2, m2)));          // holds m2, waits b2
            blocker.awaitWaiters(6, futures);
            blocker.rollback();
            responses = workers.results(futures);
        }

        assertNoServerErrors(responses);
        assertThat(responses.get(2).status()).as(responses.get(2).body()).isEqualTo(200);
        assertThat(responses.get(3).status()).as(responses.get(3).body()).isEqualTo(200);
        responses.forEach(r -> assertThat(r.status()).as(r.body()).isIn(200, 201, 409));
        assertThat(deadlocks()).as("pg_stat_database.deadlocks delta").isEqualTo(deadlocksBefore);
        // Stock/loan consistency and the member limit are checked by the invariant oracle after the test.
    }

    @Test
    void memberLimitHoldsWithReadCommittedPinEvenWhenThePoolDefaultIsRepeatableRead() throws Exception {
        int n = 4;
        long member = db.member();
        db.activeLoan(db.book(1), member, 1);
        db.activeLoan(db.book(1), member, 2);
        List<Long> books = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            books.add(db.book(1));
        }

        List<Response> responses;
        try (AppInstance repeatableRead = AppInstance.start(
                "--spring.datasource.hikari.transaction-isolation=TRANSACTION_REPEATABLE_READ");
             LockBlocker blocker = new LockBlocker(DATABASE).lockMember(member);
             Workers workers = new Workers(n)) {
            List<Future<Response>> futures = new ArrayList<>();
            for (long book : books) {
                futures.add(workers.submit(() -> repeatableRead.api().borrow(book, member)));
            }
            blocker.awaitWaiters(n, futures);
            blocker.rollback();
            responses = workers.results(futures);
        }

        // With READ COMMITTED pinned on the service methods the losers re-read after the member lock and get a
        // clean 409. Without the pin, REPEATABLE READ would make them pick an occupied slot -> 23505 -> 500.
        assertNoServerErrors(responses);
        assertThat(countStatus(responses, 201)).as("%s", responses).isEqualTo(1);
        responses.stream().filter(r -> r.status() != 201)
                .forEach(r -> assertProblem(r, 409, "LOAN_LIMIT_REACHED", LOAN_LIMIT_REACHED_AZ));
        assertThat(db.countActiveLoans(member)).isEqualTo(3);
    }

    private static long deadlocks() {
        return db.queryLong("SELECT deadlocks FROM pg_stat_database WHERE datname = current_database()");
    }
}
