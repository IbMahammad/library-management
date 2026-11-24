package az.library.management.acceptance;

import az.library.management.support.AbstractAcceptanceIT;
import az.library.management.support.ApiClient.Response;
import az.library.management.support.Db;
import az.library.management.support.Db.AdjustmentRow;
import az.library.management.support.Db.BookRow;
import az.library.management.support.Db.BookState;
import az.library.management.support.Db.MemberState;
import az.library.management.support.LockBlocker;
import az.library.management.support.Workers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.sql.Date;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Administrator writes racing with lending and with each other. Every interleaving is made deterministic with a
 * {@link LockBlocker}: a raw JDBC transaction holds the contested book or member row, requests are started ONE BY ONE
 * and each is awaited as parked on the lock before the next is sent. When the blocker releases, the first waiter (it
 * holds the tuple lock) runs first, so two-request tests assert one exact outcome. Beyond two the order of the others
 * is NOT fixed: once the first waiter writes a new row version, the remaining waiters follow the update
 * chain and race for the new version; such tests assert consistency for every order. Every test asserts no 5xx and the
 * final state on a fresh connection; the invariant oracle runs after every test.
 *
 * <p>Failure injection (test-created triggers, dropped after each test) proves the admin transactions roll back as a
 * whole: a stock adjustment whose history INSERT fails after the guarded stock UPDATE leaves no trace.
 */
class AdminConcurrencyIT extends AbstractAcceptanceIT {

    private static final String FAIL_FUNCTION = """
            CREATE OR REPLACE FUNCTION admin_acceptance_fail() RETURNS trigger LANGUAGE plpgsql AS $$
            BEGIN
                RAISE EXCEPTION 'acceptance test: injected failure in % on %', TG_WHEN, TG_TABLE_NAME;
            END;
            $$
            """;

    @AfterEach
    void dropTriggers() {
        db.execute("DROP TRIGGER IF EXISTS admin_fail_adjustment_insert ON book_stock_adjustment");
        db.execute("DROP TRIGGER IF EXISTS admin_fail_adjustment_insert_deferred ON book_stock_adjustment");
        db.execute("DROP TRIGGER IF EXISTS admin_fail_book_delete ON book");
        db.execute("DROP TRIGGER IF EXISTS admin_fail_book_update ON book");
        db.execute("DROP TRIGGER IF EXISTS admin_fail_member_delete ON member");
        db.execute("DROP FUNCTION IF EXISTS admin_acceptance_fail()");
    }

    // ============================================================================ (a) withdraw vs borrow, last copy

    @Test
    void withdrawalOfTheLastCopyQueuedBeforeABorrowWins() throws Exception {
        long book = db.book(1);
        long member = db.member();

        List<Response> responses = parkedInOrder(book, null,
                () -> api.adjustStock(book, "WITHDRAW", 1, "Damaged"),
                () -> api.borrow(book, member));

        assertNoServerErrors(responses);
        assertThat(responses.get(0).status()).as("%s", responses.get(0)).isEqualTo(201);
        assertProblem(responses.get(1), 409, "BOOK_UNAVAILABLE", BOOK_UNAVAILABLE_AZ);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 0, 0));
        assertThat(db.countLoans()).isZero();
        assertThat(db.adjustments(book)).extracting(AdjustmentRow::totalCopiesAfter, AdjustmentRow::availableCopiesAfter)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(0, 0));
    }

    @Test
    void borrowOfTheLastCopyQueuedBeforeAWithdrawalWins() throws Exception {
        long book = db.book(1);
        long member = db.member();

        List<Response> responses = parkedInOrder(book, null,
                () -> api.borrow(book, member),
                () -> api.adjustStock(book, "WITHDRAW", 1, "Damaged"));

        assertNoServerErrors(responses);
        assertThat(responses.get(0).status()).as("%s", responses.get(0)).isEqualTo(201);
        assertProblem(responses.get(1), 409, "NOT_ENOUGH_AVAILABLE_COPIES", NOT_ENOUGH_AVAILABLE_COPIES_AZ);
        assertThat(db.bookRow(book)).as("the borrowed copy is never withdrawn").isEqualTo(new BookRow(book, 1, 0));
        assertThat(db.adjustments(book)).isEmpty();
        assertThat(db.loans()).singleElement().satisfies(loan -> assertThat(loan.memberId()).isEqualTo(member));
    }

    /** Many requests released together without a blocker: never negative stock, exactly one copy handed out. */
    @Test
    void withdrawalsAndBorrowsRacingForTheLastCopyHandOutExactlyOne() throws Exception {
        long book = db.book(1);
        List<Long> members = List.of(db.member(), db.member(), db.member(), db.member());
        CyclicBarrier start = new CyclicBarrier(8);
        List<Response> responses;
        try (Workers workers = new Workers(8)) {
            List<Future<Response>> futures = new ArrayList<>();
            for (long member : members) {
                futures.add(workers.submit(() -> {
                    start.await(30, TimeUnit.SECONDS);
                    return api.borrow(book, member);
                }));
                futures.add(workers.submit(() -> {
                    start.await(30, TimeUnit.SECONDS);
                    return api.adjustStock(book, "WITHDRAW", 1, "Race");
                }));
            }
            responses = workers.results(futures);
        }

        assertNoServerErrors(responses);
        long borrowed = countStatus(responses, 201) - db.adjustments(book).size();
        assertThat(countStatus(responses, 201)).as("exactly one request got the copy: %s", responses).isEqualTo(1);
        responses.stream().filter(r -> r.status() != 201).forEach(r -> assertThat(r.code())
                .isIn("BOOK_UNAVAILABLE", "NOT_ENOUGH_AVAILABLE_COPIES"));
        BookRow row = db.bookRow(book);
        assertThat(row.availableCopies()).isZero();
        assertThat(row.totalCopies()).isEqualTo(borrowed == 1 ? 1 : 0);
        assertThat(db.countLoans()).isEqualTo(borrowed);
    }

    // ============================================================================ (b) two withdrawals exceeding stock

    @Test
    void twoWithdrawalsThatTogetherExceedTheShelfYieldOne201AndOne409() throws Exception {
        long book = db.book(3);

        List<Response> responses = parkedInOrder(book, null,
                () -> api.adjustStock(book, "WITHDRAW", 2, "First"),
                () -> api.adjustStock(book, "WITHDRAW", 2, "Second"));

        assertNoServerErrors(responses);
        assertThat(responses.get(0).status()).as("%s", responses.get(0)).isEqualTo(201);
        assertProblem(responses.get(1), 409, "NOT_ENOUGH_AVAILABLE_COPIES", NOT_ENOUGH_AVAILABLE_COPIES_AZ);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 1, 1));
        assertThat(db.adjustments(book)).singleElement()
                .isEqualTo(new AdjustmentRow(responses.get(0).id(), book, "WITHDRAW", 2, "First", 1, 1));
    }

    /** The blocker itself withdraws and commits: every parked withdrawal must see the committed stock. */
    @Test
    void parkedWithdrawalsSeeTheStockCommittedByAnotherTransaction() throws Exception {
        long book = db.book(3);
        List<Response> responses;
        try (LockBlocker blocker = new LockBlocker(DATABASE).lockBook(book); Workers workers = new Workers(3)) {
            blocker.execute("UPDATE book SET total_copies = total_copies - 2, available_copies = available_copies - 2 "
                    + "WHERE id = ?", book);
            blocker.execute("INSERT INTO book_stock_adjustment (book_id, type, copies, reason, total_copies_after, "
                    + "available_copies_after) VALUES (?, 'WITHDRAW', 2, 'Blocker', 1, 1)", book);
            List<Future<Response>> futures = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                futures.add(workers.submit(() -> api.adjustStock(book, "WITHDRAW", 2, "Parked")));
            }
            blocker.awaitWaiters(3, futures);
            blocker.commit();
            responses = workers.results(futures);
        }

        responses.forEach(r -> assertProblem(r, 409, "NOT_ENOUGH_AVAILABLE_COPIES", NOT_ENOUGH_AVAILABLE_COPIES_AZ));
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 1, 1));
        assertThat(db.adjustments(book)).extracting(AdjustmentRow::reason).containsExactly("Blocker");
    }

    /** ADD racing with ADD near the cap: the second sees the first's committed total. */
    @Test
    void twoAdditionsNearTheCapYieldOne201AndOne409() throws Exception {
        long book = db.book(9_990);

        List<Response> responses = parkedInOrder(book, null,
                () -> api.adjustStock(book, "ADD", 6, "First"),
                () -> api.adjustStock(book, "ADD", 6, "Second"));

        assertNoServerErrors(responses);
        assertThat(responses.get(0).status()).as("%s", responses.get(0)).isEqualTo(201);
        assertProblem(responses.get(1), 409, "TOTAL_COPIES_LIMIT_EXCEEDED", TOTAL_COPIES_LIMIT_EXCEEDED_AZ);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 9_996, 9_996));
    }

    // ============================================================================ (c) archive vs borrow

    @Test
    void borrowQueuedBehindAnArchiveSeesTheCommittedFlag() throws Exception {
        long book = db.book(2);
        long member = db.member();

        List<Response> responses = parkedInOrder(book, null,
                () -> api.archiveBook(book),
                () -> api.borrow(book, member));

        assertNoServerErrors(responses);
        assertThat(responses.get(0).status()).as("%s", responses.get(0)).isEqualTo(200);
        assertProblem(responses.get(1), 409, "BOOK_ARCHIVED", BOOK_ARCHIVED_AZ);
        assertThat(db.bookState(book)).satisfies(state -> {
            assertThat(state.archived()).isTrue();
            assertThat(state.availableCopies()).isEqualTo(2);
        });
        assertThat(db.countLoans()).isZero();
    }

    @Test
    void archiveQueuedBehindABorrowLetsTheLoanCompleteAndStayReturnable() throws Exception {
        long book = db.book(2);
        long member = db.member();

        List<Response> responses = parkedInOrder(book, null,
                () -> api.borrow(book, member),
                () -> api.archiveBook(book));

        assertNoServerErrors(responses);
        assertThat(responses.get(0).status()).as("%s", responses.get(0)).isEqualTo(201);
        assertThat(responses.get(1).status()).as("%s", responses.get(1)).isEqualTo(200);
        assertThat(responses.get(1).json().path("availableCopies").asInt()).as("archive sees the committed borrow")
                .isEqualTo(1);
        assertThat(db.bookState(book).archived()).isTrue();
        Response returned = api.returnLoan(responses.get(0).id());
        assertThat(returned.status()).as("%s", returned).isEqualTo(200);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 2, 2));
    }

    /** The blocker archives the book itself and commits: all parked borrows see the flag. */
    @Test
    void parkedBorrowsSeeAnArchiveCommittedByAnotherTransaction() throws Exception {
        long book = db.book(5);
        List<Long> members = List.of(db.member(), db.member(), db.member(), db.member());
        List<Response> responses;
        try (LockBlocker blocker = new LockBlocker(DATABASE).lockBook(book); Workers workers = new Workers(4)) {
            blocker.execute("UPDATE book SET archived = true WHERE id = ?", book);
            List<Future<Response>> futures = new ArrayList<>();
            for (long member : members) {
                futures.add(workers.submit(() -> api.borrow(book, member)));
            }
            blocker.awaitWaiters(4, futures);
            blocker.commit();
            responses = workers.results(futures);
        }

        responses.forEach(r -> assertProblem(r, 409, "BOOK_ARCHIVED", BOOK_ARCHIVED_AZ));
        assertThat(db.countLoans()).isZero();
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 5, 5));
    }

    // ============================================================================ (d) deactivate vs borrow

    @Test
    void borrowQueuedBehindADeactivationSeesTheCommittedFlag() throws Exception {
        long book = db.book(2);
        long member = db.member();

        List<Response> responses = parkedInOrder(null, member,
                () -> api.deactivateMember(member),
                () -> api.borrow(book, member));

        assertNoServerErrors(responses);
        assertThat(responses.get(0).status()).as("%s", responses.get(0)).isEqualTo(200);
        assertProblem(responses.get(1), 409, "MEMBER_INACTIVE", MEMBER_INACTIVE_AZ);
        assertThat(db.memberState(member).active()).isFalse();
        assertThat(db.countLoans()).isZero();
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 2, 2));
    }

    @Test
    void deactivationQueuedBehindABorrowLetsTheLoanCompleteAndStayReturnable() throws Exception {
        long book = db.book(2);
        long member = db.member();

        List<Response> responses = parkedInOrder(null, member,
                () -> api.borrow(book, member),
                () -> api.deactivateMember(member));

        assertNoServerErrors(responses);
        assertThat(responses.get(0).status()).as("%s", responses.get(0)).isEqualTo(201);
        assertThat(responses.get(1).status()).as("%s", responses.get(1)).isEqualTo(200);
        assertThat(db.memberState(member).active()).isFalse();
        assertThat(db.countActiveLoans(member)).isEqualTo(1);
        assertThat(api.returnLoan(responses.get(0).id()).status()).isEqualTo(200);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 2, 2));
    }

    /** The blocker deactivates the member itself and commits: parked borrows of different books all see it. */
    @Test
    void parkedBorrowsSeeADeactivationCommittedByAnotherTransaction() throws Exception {
        long member = db.member();
        List<Long> books = List.of(db.book(1), db.book(1), db.book(1));
        List<Response> responses;
        try (LockBlocker blocker = new LockBlocker(DATABASE).lockMember(member); Workers workers = new Workers(3)) {
            blocker.execute("UPDATE member SET active = false WHERE id = ?", member);
            List<Future<Response>> futures = new ArrayList<>();
            for (long book : books) {
                futures.add(workers.submit(() -> api.borrow(book, member)));
            }
            blocker.awaitWaiters(3, futures);
            blocker.commit();
            responses = workers.results(futures);
        }

        responses.forEach(r -> assertProblem(r, 409, "MEMBER_INACTIVE", MEMBER_INACTIVE_AZ));
        assertThat(db.countLoans()).isZero();
        books.forEach(book -> assertThat(db.availableCopies(book)).isEqualTo(1));
    }

    // ============================================================================ (e) delete vs borrow / adjustment

    @Test
    void borrowQueuedBehindABookDeleteIs404() throws Exception {
        long book = db.book(1);
        long member = db.member();

        List<Response> responses = parkedInOrder(book, null,
                () -> api.deleteBook(book),
                () -> api.borrow(book, member));

        assertNoServerErrors(responses);
        assertThat(responses.get(0).status()).as("%s", responses.get(0)).isEqualTo(204);
        assertProblem(responses.get(1), 404, "BOOK_NOT_FOUND", BOOK_NOT_FOUND_AZ);
        assertThat(db.bookState(book)).isNull();
        assertThat(db.countLoans()).isZero();
    }

    @Test
    void bookDeleteQueuedBehindABorrowIs409AndTheLoanSurvives() throws Exception {
        long book = db.book(1);
        long member = db.member();

        List<Response> responses = parkedInOrder(book, null,
                () -> api.borrow(book, member),
                () -> api.deleteBook(book));

        assertNoServerErrors(responses);
        assertThat(responses.get(0).status()).as("%s", responses.get(0)).isEqualTo(201);
        assertProblem(responses.get(1), 409, "BOOK_HAS_HISTORY", BOOK_HAS_HISTORY_AZ);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 1, 0));
        assertThat(db.loan(responses.get(0).id())).isNotNull();
    }

    @Test
    void stockAdjustmentQueuedBehindABookDeleteIs404AndDeleteQueuedBehindOneIs409() throws Exception {
        long deleted = db.book(2);
        List<Response> deleteFirst = parkedInOrder(deleted, null,
                () -> api.deleteBook(deleted),
                () -> api.adjustStock(deleted, "ADD", 1, "Late delivery"));
        assertNoServerErrors(deleteFirst);
        assertThat(deleteFirst.get(0).status()).as("%s", deleteFirst.get(0)).isEqualTo(204);
        assertProblem(deleteFirst.get(1), 404, "BOOK_NOT_FOUND", BOOK_NOT_FOUND_AZ);
        assertThat(db.bookState(deleted)).isNull();

        long kept = db.book(2);
        List<Response> adjustFirst = parkedInOrder(kept, null,
                () -> api.adjustStock(kept, "WITHDRAW", 1, "Damaged"),
                () -> api.deleteBook(kept));
        assertNoServerErrors(adjustFirst);
        assertThat(adjustFirst.get(0).status()).as("%s", adjustFirst.get(0)).isEqualTo(201);
        assertProblem(adjustFirst.get(1), 409, "BOOK_HAS_HISTORY", BOOK_HAS_HISTORY_AZ);
        assertThat(db.bookRow(kept)).isEqualTo(new BookRow(kept, 1, 1));
        assertThat(db.countRows("book_stock_adjustment")).isEqualTo(1);
    }

    @Test
    void borrowQueuedBehindAMemberDeleteIs404() throws Exception {
        long book = db.book(1);
        long member = db.member();

        List<Response> responses = parkedInOrder(null, member,
                () -> api.deleteMember(member),
                () -> api.borrow(book, member));

        assertNoServerErrors(responses);
        assertThat(responses.get(0).status()).as("%s", responses.get(0)).isEqualTo(204);
        assertProblem(responses.get(1), 404, "MEMBER_NOT_FOUND", MEMBER_NOT_FOUND_AZ);
        assertThat(db.memberState(member)).isNull();
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 1, 1));
    }

    @Test
    void memberDeleteQueuedBehindABorrowIs409AndTheLoanSurvives() throws Exception {
        long book = db.book(1);
        long member = db.member();

        List<Response> responses = parkedInOrder(null, member,
                () -> api.borrow(book, member),
                () -> api.deleteMember(member));

        assertNoServerErrors(responses);
        assertThat(responses.get(0).status()).as("%s", responses.get(0)).isEqualTo(201);
        assertProblem(responses.get(1), 409, "MEMBER_HAS_HISTORY", MEMBER_HAS_HISTORY_AZ);
        assertThat(db.memberState(member)).isNotNull();
        assertThat(db.countActiveLoans(member)).isEqualTo(1);
    }

    /**
     * Backstop: a writer that bypasses the protocol inserts loan history WITHOUT the book lock (its FK check only
     * takes FOR KEY SHARE, which the delete's FOR NO KEY UPDATE lock does not conflict with). The delete's history
     * check cannot see the uncommitted row; its DELETE then waits on the writer and, once that commits, PostgreSQL's
     * ON DELETE RESTRICT rejects it (SQLSTATE 23001). The contract: 409 BOOK_HAS_HISTORY, never a 500 or an orphan.
     */
    @Test
    void bookDeleteRacingWithUnlockedHistoryInsertIsRejectedByTheForeignKeyAs409() throws Exception {
        long book = db.book(1);
        long member = db.member();
        Response response;
        try (LockBlocker blocker = new LockBlocker(DATABASE); Workers workers = new Workers(1)) {
            insertReturnedLoan(blocker, book, member);
            Future<Response> deleting = workers.submit(() -> api.deleteBook(book));
            blocker.awaitWaiters(1, List.of(deleting));
            blocker.commit();
            response = workers.result(deleting);
        }

        assertProblem(response, 409, "BOOK_HAS_HISTORY", BOOK_HAS_HISTORY_AZ);
        assertThat(db.bookState(book)).isNotNull();
        assertThat(db.countLoans()).isEqualTo(1);
    }

    @Test
    void bookDeleteRacingWithUnlockedAdjustmentInsertIsRejectedByTheForeignKeyAs409() throws Exception {
        long book = db.book(2);
        Response response;
        try (LockBlocker blocker = new LockBlocker(DATABASE); Workers workers = new Workers(1)) {
            blocker.execute("INSERT INTO book_stock_adjustment (book_id, type, copies, reason, total_copies_after, "
                    + "available_copies_after) VALUES (?, 'ADD', 1, 'Unlocked writer', 2, 2)", book);
            Future<Response> deleting = workers.submit(() -> api.deleteBook(book));
            blocker.awaitWaiters(1, List.of(deleting));
            blocker.commit();
            response = workers.result(deleting);
        }

        assertProblem(response, 409, "BOOK_HAS_HISTORY", BOOK_HAS_HISTORY_AZ);
        assertThat(db.bookState(book)).isNotNull();
        assertThat(db.adjustments(book)).hasSize(1);
    }

    @Test
    void memberDeleteRacingWithUnlockedLoanInsertIsRejectedByTheForeignKeyAs409() throws Exception {
        long book = db.book(1);
        long member = db.member();
        Response response;
        try (LockBlocker blocker = new LockBlocker(DATABASE); Workers workers = new Workers(1)) {
            insertReturnedLoan(blocker, book, member);
            Future<Response> deleting = workers.submit(() -> api.deleteMember(member));
            blocker.awaitWaiters(1, List.of(deleting));
            blocker.commit();
            response = workers.result(deleting);
        }

        assertProblem(response, 409, "MEMBER_HAS_HISTORY", MEMBER_HAS_HISTORY_AZ);
        assertThat(db.memberState(member)).isNotNull();
        assertThat(db.countLoans()).isEqualTo(1);
    }

    /** Same race, but the unlocked writer rolls back: the delete goes through. */
    @Test
    void bookDeleteWaitingOnARolledBackHistoryInsertSucceeds() throws Exception {
        long book = db.book(1);
        long member = db.member();
        Response response;
        try (LockBlocker blocker = new LockBlocker(DATABASE); Workers workers = new Workers(1)) {
            insertReturnedLoan(blocker, book, member);
            Future<Response> deleting = workers.submit(() -> api.deleteBook(book));
            blocker.awaitWaiters(1, List.of(deleting));
            blocker.rollback();
            response = workers.result(deleting);
        }

        assertThat(response.status()).as("%s", response).isEqualTo(204);
        assertThat(db.bookState(book)).isNull();
        assertThat(db.countLoans()).isZero();
    }

    // ============================================================================ (f) metadata edit vs stock writers

    /** T12: the blocker performs a borrow (stock -1 and a loan) while a title edit is parked on the book lock. */
    @Test
    void parkedTitleEditDoesNotOverwriteStockCommittedByABorrow() throws Exception {
        long book = db.book("Before", "Author", null, 2, 2, false);
        long member = db.member();
        Response edit;
        try (LockBlocker blocker = new LockBlocker(DATABASE).lockBook(book); Workers workers = new Workers(1)) {
            blocker.execute("UPDATE book SET available_copies = available_copies - 1 WHERE id = ?", book);
            blocker.execute("INSERT INTO loan (book_id, member_id, status, active_slot, borrow_date) "
                    + "VALUES (?, ?, 'ACTIVE', 1, ?)", book, member, Date.valueOf(Db.OLD_BORROW_DATE));
            Future<Response> editing = workers.submit(() -> api.updateBook(book, "After", "Author", null));
            blocker.awaitWaiters(1, List.of(editing));
            blocker.commit();
            edit = workers.result(editing);
        }

        assertThat(edit.status()).as("%s", edit).isEqualTo(200);
        assertThat(edit.json().path("availableCopies").asInt()).as("response built after the lock").isEqualTo(1);
        assertThat(db.bookState(book)).isEqualTo(new BookState(book, "After", "Author", null, 2, 1, false));
    }

    @Test
    void titleEditQueuedBehindAStockAdjustmentDoesNotOverwriteStock() throws Exception {
        long book = db.book("Before", "Author", null, 3, 3, false);

        List<Response> responses = parkedInOrder(book, null,
                () -> api.adjustStock(book, "ADD", 2, "Delivery"),
                () -> api.updateBook(book, "After", "New Author", "978-9952-34-123-4"));

        assertNoServerErrors(responses);
        assertThat(responses).extracting(Response::status).containsExactly(201, 200);
        assertThat(responses.get(1).json().path("totalCopies").asInt()).as("edit sees the committed ADD").isEqualTo(5);
        assertThat(db.bookState(book))
                .isEqualTo(new BookState(book, "After", "New Author", "978-9952-34-123-4", 5, 5, false));
    }

    /**
     * Five writers parked on one book. Only the first waiter's position is fixed: once it writes a new row version the
     * remaining waiters follow the update chain and race for the new version, so the outcome is asserted for every
     * order: the edit never loses or overwrites a stock change, the archive and the edit both stick, and the borrow
     * either completes (it ran before the archive) or is refused with BOOK_ARCHIVED.
     */
    @Test
    void titleEditArchiveAndStockWritesParkedTogetherKeepEveryChange() throws Exception {
        long book = db.book("Before", "Author", null, 3, 3, false);
        long member = db.member();

        List<Response> responses = parkedInOrder(book, null,
                () -> api.adjustStock(book, "ADD", 2, "Delivery"),
                () -> api.archiveBook(book),
                () -> api.updateBook(book, "After", "New Author", "978-9952-34-123-4"),
                () -> api.adjustStock(book, "WITHDRAW", 1, "Damaged"),
                () -> api.borrow(book, member));

        assertNoServerErrors(responses);
        assertThat(responses.subList(0, 4)).extracting(Response::status).containsExactly(201, 200, 200, 201);
        Response borrow = responses.get(4);
        boolean borrowed = borrow.status() == 201;
        if (!borrowed) {
            assertProblem(borrow, 409, "BOOK_ARCHIVED", BOOK_ARCHIVED_AZ);
        }
        assertThat(responses.get(2).json().path("totalCopies").asInt()).isIn(4, 5);
        assertThat(db.bookState(book)).isEqualTo(new BookState(book, "After", "New Author", "978-9952-34-123-4",
                4, borrowed ? 3 : 4, true));
        assertThat(db.adjustments(book)).extracting(AdjustmentRow::totalCopiesAfter).containsExactly(5, 4);
        assertThat(db.countActiveLoans(member)).isEqualTo(borrowed ? 1 : 0);
    }

    @Test
    void memberEditQueuedBehindADeactivationDoesNotReactivate() throws Exception {
        long member = db.member("Before", "before@example.az", true);

        List<Response> responses = parkedInOrder(null, member,
                () -> api.deactivateMember(member),
                () -> api.updateMember(member, "After", "after@example.az"));

        assertNoServerErrors(responses);
        assertThat(responses).extracting(Response::status).containsExactly(200, 200);
        assertThat(responses.get(1).json().path("active").asBoolean()).isFalse();
        assertThat(db.memberState(member)).isEqualTo(new MemberState(member, "After", "after@example.az", false));
    }

    /**
     * Lending and every admin write parked on one book: no deadlock, no 5xx. The return is the first waiter and runs
     * first; the others race for the updated row (see above), so each possible outcome is checked for consistency.
     */
    @Test
    void mixedLendingAndAdminWritesOnOneBookStayConsistentInAnyOrder() throws Exception {
        long book = db.book("Title", "Author", null, 2, 2, false);
        long loan = db.activeLoan(book, db.member(), 1); // available 1
        long borrower = db.member();

        List<Response> responses = parkedInOrder(book, null,
                () -> api.returnLoan(loan),                                   // first: available 2
                () -> api.updateBook(book, "Renamed", "Author", null),
                () -> api.adjustStock(book, "WITHDRAW", 2, "Inventory"),
                () -> api.borrow(book, borrower),
                () -> api.archiveBook(book),
                () -> api.adjustStock(book, "ADD", 1, "Replacement"));

        assertNoServerErrors(responses);
        assertThat(responses.get(0).status()).as("%s", responses.get(0)).isEqualTo(200);
        assertThat(responses.get(1).status()).as("%s", responses.get(1)).isEqualTo(200);
        assertThat(responses.get(4).status()).as("%s", responses.get(4)).isEqualTo(200);
        assertThat(responses.get(5).status()).as("%s", responses.get(5)).isEqualTo(201);
        Response withdraw = responses.get(2);
        Response borrow = responses.get(3);
        boolean withdrawn = withdraw.status() == 201;
        boolean borrowed = borrow.status() == 201;
        if (!withdrawn) {
            assertProblem(withdraw, 409, "NOT_ENOUGH_AVAILABLE_COPIES", NOT_ENOUGH_AVAILABLE_COPIES_AZ);
        }
        if (!borrowed) {
            assertThat(borrow.status()).as("%s", borrow).isEqualTo(409);
            assertThat(borrow.code()).isIn("BOOK_UNAVAILABLE", "BOOK_ARCHIVED");
        }
        // The withdrawal can only fail because the borrow took a copy first.
        assertThat(withdrawn || borrowed).as("%s", responses).isTrue();
        int total = 2 + 1 - (withdrawn ? 2 : 0);
        assertThat(db.bookState(book)).isEqualTo(new BookState(book, "Renamed", "Author", null,
                total, total - (borrowed ? 1 : 0), true));
        assertThat(db.adjustments(book)).hasSize(withdrawn ? 2 : 1);
        assertThat(db.loan(loan).status()).isEqualTo("RETURNED");
        assertThat(db.countActiveLoans(borrower)).isEqualTo(borrowed ? 1 : 0);
    }

    // ============================================================================ (g) unique races on edits

    @Test
    void isbnTakenByAConcurrentUncommittedEditIs409OnceItCommits() throws Exception {
        long first = db.book("First", "A", null, 1, 1, false);
        long second = db.book("Second", "B", null, 1, 1, false);
        Response response;
        try (LockBlocker blocker = new LockBlocker(DATABASE); Workers workers = new Workers(1)) {
            blocker.execute("UPDATE book SET isbn = '978-9952-34-123-4' WHERE id = ?", first);
            Future<Response> editing = workers.submit(() -> api.updateBook(second, "Second", "B", "978-9952-34-123-4"));
            blocker.awaitWaiters(1, List.of(editing)); // waits in the unique check on the blocker's transaction
            blocker.commit();
            response = workers.result(editing);
        }

        assertProblem(response, 409, "BOOK_ISBN_ALREADY_EXISTS", ISBN_CONFLICT_AZ);
        assertThat(db.bookState(first).isbn()).isEqualTo("978-9952-34-123-4");
        assertThat(db.bookState(second).isbn()).isNull();
    }

    @Test
    void isbnFreedByARolledBackEditCanBeTaken() throws Exception {
        long first = db.book("First", "A", null, 1, 1, false);
        long second = db.book("Second", "B", null, 1, 1, false);
        Response response;
        try (LockBlocker blocker = new LockBlocker(DATABASE); Workers workers = new Workers(1)) {
            blocker.execute("UPDATE book SET isbn = '978-9952-34-123-4' WHERE id = ?", first);
            Future<Response> editing = workers.submit(() -> api.updateBook(second, "Second", "B", "978-9952-34-123-4"));
            blocker.awaitWaiters(1, List.of(editing));
            blocker.rollback();
            response = workers.result(editing);
        }

        assertThat(response.status()).as("%s", response).isEqualTo(200);
        assertThat(db.bookState(first).isbn()).isNull();
        assertThat(db.bookState(second).isbn()).isEqualTo("978-9952-34-123-4");
    }

    @Test
    void emailTakenByAConcurrentUncommittedEditIs409OnceItCommits() throws Exception {
        long first = db.member("First", "first@example.az", true);
        long second = db.member("Second", "second@example.az", true);
        Response response;
        try (LockBlocker blocker = new LockBlocker(DATABASE); Workers workers = new Workers(1)) {
            blocker.execute("UPDATE member SET email = 'taken@example.az' WHERE id = ?", first);
            Future<Response> editing = workers.submit(() -> api.updateMember(second, "Second", "TAKEN@example.az"));
            blocker.awaitWaiters(1, List.of(editing));
            blocker.commit();
            response = workers.result(editing);
        }

        assertProblem(response, 409, "MEMBER_EMAIL_ALREADY_EXISTS", EMAIL_CONFLICT_AZ);
        assertThat(db.memberState(second).email()).isEqualTo("second@example.az");
    }

    @Test
    void twoEditsSettingTheSameIsbnOnTwoBooksYieldOne200AndOne409() throws Exception {
        long first = db.book("First", "A", null, 1, 1, false);
        long second = db.book("Second", "B", null, 1, 1, false);

        List<Response> responses = simultaneously(
                () -> api.updateBook(first, "First", "A", "978-9952-34-999-1"),
                () -> api.updateBook(second, "Second", "B", "978-9952-34-999-1"));

        assertNoServerErrors(responses);
        assertThat(countStatus(responses, 200)).as("%s", responses).isEqualTo(1);
        responses.stream().filter(r -> r.status() != 200)
                .forEach(r -> assertProblem(r, 409, "BOOK_ISBN_ALREADY_EXISTS", ISBN_CONFLICT_AZ));
        assertThat(db.queryLong("SELECT count(*) FROM book WHERE isbn = '978-9952-34-999-1'")).isEqualTo(1);
    }

    @Test
    void twoEditsSettingTheSameEmailOnTwoMembersYieldOne200AndOne409() throws Exception {
        long first = db.member("First", "first@example.az", true);
        long second = db.member("Second", "second@example.az", true);

        List<Response> responses = simultaneously(
                () -> api.updateMember(first, "First", "same@example.az"),
                () -> api.updateMember(second, "Second", "SAME@example.az"));

        assertNoServerErrors(responses);
        assertThat(countStatus(responses, 200)).as("%s", responses).isEqualTo(1);
        responses.stream().filter(r -> r.status() != 200)
                .forEach(r -> assertProblem(r, 409, "MEMBER_EMAIL_ALREADY_EXISTS", EMAIL_CONFLICT_AZ));
        assertThat(db.queryLong("SELECT count(*) FROM member WHERE email = 'same@example.az'")).isEqualTo(1);
    }

    // ============================================================================ (h) rollback on failure

    /** The guarded stock UPDATE has executed when the history INSERT fails: both must roll back. */
    @Test
    void stockAdjustmentWhoseHistoryInsertFailsRollsBackTheStockChange() {
        long book = db.book(3);
        db.execute(FAIL_FUNCTION);
        db.execute("CREATE TRIGGER admin_fail_adjustment_insert BEFORE INSERT ON book_stock_adjustment "
                + "FOR EACH ROW EXECUTE FUNCTION admin_acceptance_fail()");

        Response add = api.adjustStock(book, "ADD", 2, "Delivery");
        Response withdraw = api.adjustStock(book, "WITHDRAW", 1, "Damaged");

        for (Response response : List.of(add, withdraw)) {
            assertServerError(response);
            assertProblem(response, 500, "INTERNAL_ERROR", "Gözlənilməz server xətası baş verdi");
            assertThat(response.body()).doesNotContain("acceptance", "trigger", "P0001", "SQL");
        }
        assertThat(db.bookRow(book)).as("stock UPDATE rolled back").isEqualTo(new BookRow(book, 3, 3));
        assertThat(db.countRows("book_stock_adjustment")).isZero();

        db.execute("DROP TRIGGER admin_fail_adjustment_insert ON book_stock_adjustment");
        Response recovered = api.adjustStock(book, "ADD", 2, "Delivery");
        assertThat(recovered.status()).as("lock released, pool healthy: %s", recovered).isEqualTo(201);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 5, 5));
    }

    @Test
    void stockAdjustmentRejectedAtCommitPersistsNothing() {
        long book = db.book(3);
        db.execute(FAIL_FUNCTION);
        db.execute("CREATE CONSTRAINT TRIGGER admin_fail_adjustment_insert_deferred AFTER INSERT ON book_stock_adjustment "
                + "DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION admin_acceptance_fail()");

        Response response = api.adjustStock(book, "WITHDRAW", 2, "Damaged");

        assertServerError(response);
        assertProblem(response, 500, "INTERNAL_ERROR", "Gözlənilməz server xətası baş verdi");
        assertThat(response.header("Retry-After")).isNull();
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 3, 3));
        assertThat(db.countRows("book_stock_adjustment")).isZero();
    }

    @Test
    void failingDeletesLeaveBookAndMemberInPlace() {
        long book = db.book(1);
        long member = db.member();
        db.execute(FAIL_FUNCTION);
        db.execute("CREATE TRIGGER admin_fail_book_delete BEFORE DELETE ON book "
                + "FOR EACH ROW EXECUTE FUNCTION admin_acceptance_fail()");
        db.execute("CREATE TRIGGER admin_fail_member_delete BEFORE DELETE ON member "
                + "FOR EACH ROW EXECUTE FUNCTION admin_acceptance_fail()");

        assertProblem(api.deleteBook(book), 500, "INTERNAL_ERROR", null);
        assertProblem(api.deleteMember(member), 500, "INTERNAL_ERROR", null);
        assertThat(db.bookState(book)).isNotNull();
        assertThat(db.memberState(member)).isNotNull();

        db.execute("DROP TRIGGER admin_fail_book_delete ON book");
        db.execute("DROP TRIGGER admin_fail_member_delete ON member");
        assertThat(api.deleteBook(book).status()).isEqualTo(204);
        assertThat(api.deleteMember(member).status()).isEqualTo(204);
    }

    @Test
    void failingMetadataEditAndArchiveChangeNothing() {
        long book = db.book("Title", "Author", null, 2, 2, false);
        BookState before = db.bookState(book);
        db.execute(FAIL_FUNCTION);
        db.execute("CREATE TRIGGER admin_fail_book_update AFTER UPDATE ON book "
                + "FOR EACH ROW EXECUTE FUNCTION admin_acceptance_fail()");

        assertProblem(api.updateBook(book, "Changed", "Changed", "978-9952-34-123-4"), 500, "INTERNAL_ERROR", null);
        assertProblem(api.archiveBook(book), 500, "INTERNAL_ERROR", null);
        assertProblem(api.adjustStock(book, "ADD", 1, "r"), 500, "INTERNAL_ERROR", null);

        assertThat(db.bookState(book)).isEqualTo(before);
        assertThat(db.countRows("book_stock_adjustment")).isZero();
    }

    // ============================================================================ helpers

    /**
     * Holds the book and/or member row with a raw JDBC lock, starts the requests one at a time (each awaited as parked
     * before the next is sent), releases the lock by rolling back, and returns the responses in submission order. The
     * first request runs first; with two requests the order is therefore fixed, with more the others may run in any
     * order (see class Javadoc).
     */
    @SafeVarargs
    private List<Response> parkedInOrder(Long bookId, Long memberId, Callable<Response>... requests) throws Exception {
        try (LockBlocker blocker = new LockBlocker(DATABASE); Workers workers = new Workers(requests.length)) {
            if (bookId != null) {
                blocker.lockBook(bookId);
            }
            if (memberId != null) {
                blocker.lockMember(memberId);
            }
            List<Future<Response>> futures = new ArrayList<>();
            for (Callable<Response> request : requests) {
                futures.add(workers.submit(request));
                blocker.awaitWaiters(futures.size(), futures);
            }
            blocker.rollback();
            return workers.results(futures);
        }
    }

    @SafeVarargs
    private List<Response> simultaneously(Callable<Response>... requests) throws Exception {
        CyclicBarrier start = new CyclicBarrier(requests.length);
        try (Workers workers = new Workers(requests.length)) {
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

    /** History-only loan inserted by the blocker without locking book or member (FK check takes FOR KEY SHARE). */
    private static void insertReturnedLoan(LockBlocker blocker, long book, long member) {
        blocker.execute("INSERT INTO loan (book_id, member_id, status, active_slot, borrow_date, return_date) "
                        + "VALUES (?, ?, 'RETURNED', 1, ?, ?)", book, member, Date.valueOf(Db.OLD_BORROW_DATE),
                Date.valueOf(Db.OLD_BORROW_DATE.plusDays(1)));
    }
}
