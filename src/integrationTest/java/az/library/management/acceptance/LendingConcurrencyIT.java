package az.library.management.acceptance;

import az.library.management.support.AbstractAcceptanceIT;
import az.library.management.support.ApiClient.Response;
import az.library.management.support.Db.BookRow;
import az.library.management.support.Db.LoanRow;
import az.library.management.support.LockBlocker;
import az.library.management.support.Workers;
import org.junit.jupiter.api.Test;

import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Concurrency acceptance tests (transactions.md section 8). Races are made deterministic with a {@link LockBlocker}:
 * a raw JDBC transaction holds the contested row lock, workers are started, the test waits (polling pg_stat_activity,
 * no sleeps) until exactly N requests are parked on the lock, then the blocker releases them all at once.
 * At most 9 parked workers per test (Hikari pool of 10).
 */
class LendingConcurrencyIT extends AbstractAcceptanceIT {

    /** T1b: two eligible members compete for the last copy. */
    @Test
    void twoMembersCompeteForTheLastCopy() throws Exception {
        long book = db.book(1);
        long m1 = db.member();
        long m2 = db.member();

        List<Response> responses;
        try (LockBlocker blocker = new LockBlocker(DATABASE).lockBook(book); Workers workers = new Workers(2)) {
            List<Future<Response>> futures = List.of(
                    workers.submit(() -> api.borrow(book, m1)),
                    workers.submit(() -> api.borrow(book, m2)));
            blocker.awaitWaiters(2, futures);
            blocker.rollback();
            responses = workers.results(futures);
        }

        assertThat(countStatus(responses, 201)).as("%s", responses).isEqualTo(1);
        // responses.get(i) belongs to the request sent for member i (results keep the submission order).
        boolean firstWon = responses.get(0).status() == 201;
        Response winner = firstWon ? responses.get(0) : responses.get(1);
        Response loser = firstWon ? responses.get(1) : responses.get(0);
        long winningMember = firstWon ? m1 : m2;
        long losingMember = firstWon ? m2 : m1;
        assertProblem(loser, 409, "BOOK_UNAVAILABLE", BOOK_UNAVAILABLE_AZ);
        // The single committed loan belongs to the member whose request won; the other member has none.
        assertThat(db.loans()).singleElement().satisfies(row -> {
            assertThat(row.id()).isEqualTo(winner.id());
            assertThat(row.memberId()).isEqualTo(winningMember);
            assertThat(row.bookId()).isEqualTo(book);
        });
        assertThat(db.countActiveLoans(losingMember)).isZero();
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 1, 0));
    }

    /** T1: the blocker itself borrows the last copy and commits; every parked request must see the committed stock. */
    @Test
    void parkedBorrowsSeeTheCommittedStockOfAConcurrentBorrow() throws Exception {
        long book = db.book(1);
        long holder = db.member();
        List<Long> members = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            members.add(db.member());
        }

        List<Response> responses;
        try (LockBlocker blocker = new LockBlocker(DATABASE).lockBook(book); Workers workers = new Workers(6)) {
            blocker.execute("UPDATE book SET available_copies = available_copies - 1 WHERE id = ?", book);
            blocker.execute("INSERT INTO loan (book_id, member_id, status, active_slot, borrow_date) "
                    + "VALUES (?, ?, 'ACTIVE', 1, ?)", book, holder, Date.valueOf(LocalDate.of(2026, 1, 1)));
            List<Future<Response>> futures = new ArrayList<>();
            for (long member : members) {
                futures.add(workers.submit(() -> api.borrow(book, member)));
            }
            blocker.awaitWaiters(6, futures);
            blocker.commit();
            responses = workers.results(futures);
        }

        for (Response response : responses) {
            assertProblem(response, 409, "BOOK_UNAVAILABLE", BOOK_UNAVAILABLE_AZ);
        }
        assertThat(db.loans()).hasSize(1).allMatch(l -> l.memberId() == holder);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 1, 0));
    }

    /** 16 concurrent borrows of the last copy, released together by a barrier (no blocker: exceeds the pool). */
    @Test
    void sixteenThreadsRaceForTheLastCopy() throws Exception {
        int threads = 16;
        long book = db.book(1);
        List<Long> members = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            members.add(db.member());
        }
        CyclicBarrier start = new CyclicBarrier(threads);

        List<Response> responses;
        try (Workers workers = new Workers(threads)) {
            List<Future<Response>> futures = new ArrayList<>();
            for (long member : members) {
                futures.add(workers.submit(() -> {
                    start.await(30, TimeUnit.SECONDS);
                    return api.borrow(book, member);
                }));
            }
            responses = workers.results(futures);
        }

        assertNoServerErrors(responses);
        assertThat(countStatus(responses, 201)).as("%s", responses).isEqualTo(1);
        responses.stream().filter(r -> r.status() != 201)
                .forEach(r -> assertProblem(r, 409, "BOOK_UNAVAILABLE", BOOK_UNAVAILABLE_AZ));
        assertThat(db.loans()).hasSize(1);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 1, 0));
    }

    /** T2: one member with two ACTIVE loans requests two different available books at the same time. */
    @Test
    void memberWithTwoActiveLoansRacesForTwoBooks() throws Exception {
        long member = db.member();
        db.activeLoan(db.book(1), member, 1);
        db.activeLoan(db.book(1), member, 2);
        long bookA = db.book(2);
        long bookB = db.book(2);

        List<Response> responses;
        try (LockBlocker blocker = new LockBlocker(DATABASE).lockMember(member); Workers workers = new Workers(2)) {
            List<Future<Response>> futures = List.of(
                    workers.submit(() -> api.borrow(bookA, member)),
                    workers.submit(() -> api.borrow(bookB, member)));
            blocker.awaitWaiters(2, futures);
            blocker.rollback();
            responses = workers.results(futures);
        }

        assertThat(countStatus(responses, 201)).as("%s", responses).isEqualTo(1);
        Response winner = responses.stream().filter(r -> r.status() == 201).findFirst().orElseThrow();
        Response loser = responses.stream().filter(r -> r.status() != 201).findFirst().orElseThrow();
        assertProblem(loser, 409, "LOAN_LIMIT_REACHED", LOAN_LIMIT_REACHED_AZ);
        assertThat(db.countActiveLoans(member)).isEqualTo(3);
        long winningBook = winner.json().path("bookId").asLong();
        long losingBook = winningBook == bookA ? bookB : bookA;
        // The new loan belongs to the winning book and takes the only free slot (3).
        assertThat(db.loan(winner.id())).satisfies(row -> {
            assertThat(row.bookId()).isEqualTo(winningBook);
            assertThat(row.activeSlot()).isEqualTo(3);
            assertThat(row.status()).isEqualTo("ACTIVE");
        });
        assertThat(db.availableCopies(winningBook)).isEqualTo(1);
        assertThat(db.availableCopies(losingBook)).as("only the winning book loses a copy").isEqualTo(2);
    }

    /** T2 variant: many parked borrows of different books by one member (2 ACTIVE): exactly one wins. */
    @Test
    void manyParkedBorrowsOfOneMemberYieldExactlyOneLoan() throws Exception {
        long member = db.member();
        db.activeLoan(db.book(1), member, 1);
        db.activeLoan(db.book(1), member, 2);
        List<Long> books = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            books.add(db.book(1));
        }

        List<Response> responses;
        try (LockBlocker blocker = new LockBlocker(DATABASE).lockMember(member); Workers workers = new Workers(6)) {
            List<Future<Response>> futures = new ArrayList<>();
            for (long book : books) {
                futures.add(workers.submit(() -> api.borrow(book, member)));
            }
            blocker.awaitWaiters(6, futures);
            blocker.rollback();
            responses = workers.results(futures);
        }

        assertThat(countStatus(responses, 201)).as("%s", responses).isEqualTo(1);
        responses.stream().filter(r -> r.status() != 201)
                .forEach(r -> assertProblem(r, 409, "LOAN_LIMIT_REACHED", LOAN_LIMIT_REACHED_AZ));
        assertThat(db.countActiveLoans(member)).isEqualTo(3);
        long totalAvailable = books.stream().mapToLong(db::availableCopies).sum();
        assertThat(totalAvailable).as("exactly one of the six books lost its copy").isEqualTo(5);
    }

    /** T4 variant: two requests return the same loan; then a repeated return on a later day is still rejected. */
    @Test
    void twoConcurrentReturnsOfTheSameLoan() throws Exception {
        long book = db.book(2);
        long loan = db.activeLoan(book, db.member(), 1);
        clock.setInstant(java.time.Instant.parse("2026-11-16T08:00:00Z"));

        List<Response> responses;
        try (LockBlocker blocker = new LockBlocker(DATABASE).lockLoan(loan); Workers workers = new Workers(2)) {
            List<Future<Response>> futures = List.of(
                    workers.submit(() -> api.returnLoan(loan)),
                    workers.submit(() -> api.returnLoan(loan)));
            blocker.awaitWaiters(2, futures);
            blocker.rollback();
            responses = workers.results(futures);
        }

        assertThat(countStatus(responses, 200)).as("%s", responses).isEqualTo(1);
        Response loser = responses.stream().filter(r -> r.status() != 200).findFirst().orElseThrow();
        assertProblem(loser, 409, "LOAN_ALREADY_RETURNED", LOAN_ALREADY_RETURNED_AZ);
        assertThat(db.availableCopies(book)).as("exactly one stock increment").isEqualTo(2);
        LoanRow returned = db.loan(loan);
        assertThat(returned.status()).isEqualTo("RETURNED");
        assertThat(returned.returnDate()).isEqualTo(LocalDate.of(2026, 11, 16));

        clock.setInstant(java.time.Instant.parse("2026-11-18T08:00:00Z"));
        Response later = api.returnLoan(loan);
        assertProblem(later, 409, "LOAN_ALREADY_RETURNED", LOAN_ALREADY_RETURNED_AZ);
        assertThat(db.loan(loan)).as("first returnDate preserved").isEqualTo(returned);
        assertThat(db.availableCopies(book)).isEqualTo(2);
    }

    /** T4: the blocker performs the return itself (distinguishable date) and commits; parked returns all get 409. */
    @Test
    void parkedReturnsSeeTheCommittedReturnOfAnotherTransaction() throws Exception {
        long book = db.book(1);
        long loan = db.activeLoan(book, db.member(), 1);

        List<Response> responses;
        try (LockBlocker blocker = new LockBlocker(DATABASE).lockLoan(loan); Workers workers = new Workers(4)) {
            blocker.execute("UPDATE loan SET status = 'RETURNED', return_date = DATE '2026-01-02' WHERE id = ?", loan);
            blocker.execute("UPDATE book SET available_copies = available_copies + 1 WHERE id = ?", book);
            List<Future<Response>> futures = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                futures.add(workers.submit(() -> api.returnLoan(loan)));
            }
            blocker.awaitWaiters(4, futures);
            blocker.commit();
            responses = workers.results(futures);
        }

        responses.forEach(r -> assertProblem(r, 409, "LOAN_ALREADY_RETURNED", LOAN_ALREADY_RETURNED_AZ));
        assertThat(db.loan(loan).returnDate()).isEqualTo(LocalDate.of(2026, 1, 2));
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 1, 1));
    }

    /** T5: borrow and return of the same book (stock 0) parked behind a book lock: no deadlock, FIFO, no 5xx. */
    @Test
    void borrowAndReturnOfAnEmptyBookDoNotDeadlock() throws Exception {
        long book = db.book(1);
        long loan = db.activeLoan(book, db.member(), 1);
        long borrower = db.member();

        Response returned;
        Response borrowed;
        try (LockBlocker blocker = new LockBlocker(DATABASE).lockBook(book); Workers workers = new Workers(2)) {
            Future<Response> returning = workers.submit(() -> api.returnLoan(loan));
            blocker.awaitWaiters(1, List.of(returning));
            Future<Response> borrowing = workers.submit(() -> api.borrow(book, borrower));
            blocker.awaitWaiters(2, List.of(returning, borrowing));
            blocker.rollback();
            returned = workers.result(returning);
            borrowed = workers.result(borrowing);
        }

        assertThat(returned.status()).as("%s", returned).isEqualTo(200);
        assertThat(borrowed.status()).as("FIFO: the return went first, so the borrow finds the copy: %s", borrowed)
                .isEqualTo(201);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 1, 0));
    }

    /**
     * T14: member at the limit; one of the member's loans is being returned but the return is parked on the book lock
     * (uncommitted). A borrow by the same member answers 409 LOAN_LIMIT_REACHED immediately (it must not wait on the
     * return), and the return completes with 200 after the release.
     */
    @Test
    void borrowDoesNotWaitOnAnUncommittedReturnOfTheSameMember() throws Exception {
        long member = db.member();
        long bookOfL = db.book(1);
        db.activeLoan(db.book(1), member, 1);
        long loanL = db.activeLoan(bookOfL, member, 2);
        db.activeLoan(db.book(1), member, 3);
        long other = db.book(1);

        Response returned;
        try (LockBlocker blocker = new LockBlocker(DATABASE).lockBook(bookOfL); Workers workers = new Workers(1)) {
            Future<Response> returning = workers.submit(() -> api.returnLoan(loanL));
            blocker.awaitWaiters(1, List.of(returning));

            Response borrow = api.borrow(other, member); // answered while the blocker still holds the book lock
            assertProblem(borrow, 409, "LOAN_LIMIT_REACHED", LOAN_LIMIT_REACHED_AZ);
            assertThat(returning.isDone()).isFalse();

            blocker.rollback();
            returned = workers.result(returning);
        }

        assertThat(returned.status()).as("%s", returned).isEqualTo(200);
        assertThat(db.countActiveLoans(member)).isEqualTo(2);
        assertThat(db.availableCopies(other)).isEqualTo(1);
        assertThat(db.availableCopies(bookOfL)).isEqualTo(1);
    }
}
