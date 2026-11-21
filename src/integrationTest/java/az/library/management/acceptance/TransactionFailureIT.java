package az.library.management.acceptance;

import az.library.management.support.AbstractAcceptanceIT;
import az.library.management.support.ApiClient.Response;
import az.library.management.support.Db.BookRow;
import az.library.management.support.Db.LoanRow;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Failure injection without production test hooks: test-created PostgreSQL triggers make a statement fail AFTER the
 * first write of the lending transaction already executed (T9), or make the COMMIT itself fail (T10, deferred
 * constraint trigger). The caller must get a 5xx (never 2xx, never a 409 business conflict), and a fresh transaction
 * must show that nothing was persisted. Triggers and their function are always dropped.
 */
class TransactionFailureIT extends AbstractAcceptanceIT {

    private static final String FAIL_FUNCTION = """
            CREATE OR REPLACE FUNCTION acceptance_fail() RETURNS trigger LANGUAGE plpgsql AS $$
            BEGIN
                RAISE EXCEPTION 'acceptance test: injected failure in % on %', TG_WHEN, TG_TABLE_NAME;
            END;
            $$
            """;

    @AfterEach
    void dropTriggers() {
        db.execute("DROP TRIGGER IF EXISTS acceptance_fail_loan_insert ON loan");
        db.execute("DROP TRIGGER IF EXISTS acceptance_fail_book_update ON book");
        db.execute("DROP TRIGGER IF EXISTS acceptance_fail_loan_insert_deferred ON loan");
        db.execute("DROP TRIGGER IF EXISTS acceptance_fail_loan_update_deferred ON loan");
        db.execute("DROP FUNCTION IF EXISTS acceptance_fail()");
    }

    /** T9 borrow: the stock UPDATE has executed when the loan INSERT fails. */
    @Test
    void borrowFailingAfterTheStockUpdateRollsBackCompletely() {
        long book = db.book(2);
        long member = db.member();
        db.execute(FAIL_FUNCTION);
        db.execute("CREATE TRIGGER acceptance_fail_loan_insert BEFORE INSERT ON loan "
                + "FOR EACH ROW EXECUTE FUNCTION acceptance_fail()");

        Response response = api.borrow(book, member);

        assertServerError(response);
        assertProblem(response, 500, "INTERNAL_ERROR", "Gözlənilməz server xətası baş verdi");
        // No SQL, trigger, exception text or SQLState leaks into the body.
        assertThat(response.body()).doesNotContain("acceptance", "trigger", "P0001", "Exception", "SQL", "INSERT");
        assertThat(db.loans()).isEmpty();
        assertThat(db.bookRow(book)).as("stock decrement rolled back").isEqualTo(new BookRow(book, 2, 2));
    }

    /** T9 return: the loan UPDATE has executed when the stock UPDATE fails. */
    @Test
    void returnFailingAfterTheLoanUpdateRollsBackCompletely() {
        long book = db.book(1);
        long loan = db.activeLoan(book, db.member(), 1);
        LoanRow before = db.loan(loan);
        db.execute(FAIL_FUNCTION);
        db.execute("CREATE TRIGGER acceptance_fail_book_update BEFORE UPDATE ON book "
                + "FOR EACH ROW EXECUTE FUNCTION acceptance_fail()");

        Response response = api.returnLoan(loan);

        assertServerError(response);
        assertProblem(response, 500, "INTERNAL_ERROR", null);
        assertThat(db.loan(loan)).as("loan still ACTIVE, no return date").isEqualTo(before);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 1, 0));
    }

    /** T10 borrow: every statement succeeds; the deferred constraint trigger rejects the COMMIT. */
    @Test
    void borrowRejectedAtCommitIsAServerErrorAndPersistsNothing() {
        long book = db.book(3);
        long member = db.member();
        db.execute(FAIL_FUNCTION);
        db.execute("CREATE CONSTRAINT TRIGGER acceptance_fail_loan_insert_deferred AFTER INSERT ON loan "
                + "DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION acceptance_fail()");

        Response response = api.borrow(book, member);

        assertServerError(response);
        assertProblem(response, 500, "INTERNAL_ERROR", "Gözlənilməz server xətası baş verdi");
        assertThat(response.header("Retry-After")).as("outcome unknown: not advertised as retryable").isNull();
        assertThat(response.body()).doesNotContain("acceptance", "trigger", "P0001", "Exception", "SQL");
        assertThat(db.loans()).isEmpty();
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 3, 3));
    }

    /** T10 return: the deferred constraint trigger on loan UPDATE rejects the COMMIT. */
    @Test
    void returnRejectedAtCommitIsAServerErrorAndPersistsNothing() {
        long book = db.book(2);
        long loan = db.activeLoan(book, db.member(), 1);
        LoanRow before = db.loan(loan);
        db.execute(FAIL_FUNCTION);
        db.execute("CREATE CONSTRAINT TRIGGER acceptance_fail_loan_update_deferred AFTER UPDATE ON loan "
                + "DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION acceptance_fail()");

        Response response = api.returnLoan(loan);

        assertServerError(response);
        assertProblem(response, 500, "INTERNAL_ERROR", "Gözlənilməz server xətası baş verdi");
        assertThat(response.header("Retry-After")).as("outcome unknown: not advertised as retryable").isNull();
        assertThat(response.body()).doesNotContain("acceptance", "trigger", "P0001", "Exception", "SQL");
        assertThat(db.loan(loan)).isEqualTo(before);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 2, 1));
    }

    /** After the injected failures the pool is healthy: the next borrow on the same context succeeds. */
    @Test
    void applicationRecoversAfterAnInjectedFailure() {
        long book = db.book(1);
        long member = db.member();
        db.execute(FAIL_FUNCTION);
        db.execute("CREATE TRIGGER acceptance_fail_loan_insert BEFORE INSERT ON loan "
                + "FOR EACH ROW EXECUTE FUNCTION acceptance_fail()");
        assertServerError(api.borrow(book, member));
        db.execute("DROP TRIGGER acceptance_fail_loan_insert ON loan");

        Response ok = api.borrow(book, member);

        assertThat(ok.status()).as("%s", ok).isEqualTo(201);
        assertThat(db.loans()).extracting(LoanRow::id).isEqualTo(List.of(ok.id()));
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 1, 0));
    }
}
