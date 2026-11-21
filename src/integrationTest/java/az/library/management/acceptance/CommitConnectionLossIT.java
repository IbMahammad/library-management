package az.library.management.acceptance;

import az.library.management.support.AbstractAcceptanceIT;
import az.library.management.support.ApiClient.Response;
import az.library.management.support.AppInstance;
import az.library.management.support.Db.BookRow;
import az.library.management.support.Db.LoanRow;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Regression: the database connection dies DURING COMMIT. A test-created deferred constraint trigger terminates its
 * own backend when the transaction commits. The server cannot know whether the commit happened (unknown outcome), so
 * the answer must be 500 INTERNAL_ERROR: never 201/200 and never a retryable 503 (a client retrying a borrow after a
 * 503 could create a second loan if the first had in fact committed).
 *
 * <p>Runs against a dedicated {@link AppInstance} so the killed pooled connections never affect the shared context.
 */
class CommitConnectionLossIT extends AbstractAcceptanceIT {

    private static final String KILL_SELF_FUNCTION = """
            CREATE OR REPLACE FUNCTION acceptance_kill_self() RETURNS trigger LANGUAGE plpgsql AS $$
            BEGIN
                PERFORM pg_terminate_backend(pg_backend_pid());
                PERFORM pg_sleep(30); -- interruptible: the pending termination is processed here, before COMMIT completes
                RETURN NULL;
            END;
            $$
            """;

    private static AppInstance isolated;

    @BeforeAll
    static void startIsolatedInstance() {
        isolated = AppInstance.start();
    }

    @AfterAll
    static void stopIsolatedInstance() {
        if (isolated != null) {
            isolated.close();
        }
    }

    @AfterEach
    void dropTriggers() {
        db.execute("DROP TRIGGER IF EXISTS acceptance_kill_on_loan_insert ON loan");
        db.execute("DROP TRIGGER IF EXISTS acceptance_kill_on_loan_update ON loan");
        db.execute("DROP FUNCTION IF EXISTS acceptance_kill_self()");
    }

    @Test
    void connectionLostAtBorrowCommitIs500AndNothingIsPersisted() {
        long book = db.book(2);
        long member = db.member();
        db.execute(KILL_SELF_FUNCTION);
        db.execute("CREATE CONSTRAINT TRIGGER acceptance_kill_on_loan_insert AFTER INSERT ON loan "
                + "DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION acceptance_kill_self()");

        Response response = isolated.api().borrow(book, member);

        assertProblem(response, 500, "INTERNAL_ERROR", "Gözlənilməz server xətası baş verdi");
        assertThat(response.header("Retry-After")).as("unknown outcome is not advertised as retryable").isNull();
        assertThat(db.loans()).isEmpty();
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 2, 2));

        // The instance recovers: the dead connection is evicted and the next borrow works.
        db.execute("DROP TRIGGER acceptance_kill_on_loan_insert ON loan");
        Response next = isolated.api().borrow(book, member);
        assertThat(next.status()).as("%s", next).isEqualTo(201);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 2, 1));
    }

    @Test
    void connectionLostAtReturnCommitIs500AndNothingIsPersisted() {
        long book = db.book(1);
        long loan = db.activeLoan(book, db.member(), 1);
        LoanRow before = db.loan(loan);
        db.execute(KILL_SELF_FUNCTION);
        db.execute("CREATE CONSTRAINT TRIGGER acceptance_kill_on_loan_update AFTER UPDATE ON loan "
                + "DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION acceptance_kill_self()");

        Response response = isolated.api().returnLoan(loan);

        assertProblem(response, 500, "INTERNAL_ERROR", null);
        assertThat(response.header("Retry-After")).isNull();
        assertThat(db.loan(loan)).isEqualTo(before);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 1, 0));

        db.execute("DROP TRIGGER acceptance_kill_on_loan_update ON loan");
        Response next = isolated.api().returnLoan(loan);
        assertThat(next.status()).as("%s", next).isEqualTo(200);
    }
}
