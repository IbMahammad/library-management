package az.library.management.acceptance;

import az.library.management.support.AbstractAcceptanceIT;
import az.library.management.support.ApiClient.Response;
import az.library.management.support.LockBlocker;
import az.library.management.support.Workers;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Duplicate e-mail / ISBN under concurrency. The services check {@code existsBy...} first; these tests force the
 * check to pass and the INSERT to hit the unique index, so the 409 can only come from the real PostgreSQL error
 * through Hibernate's constraint-name extraction ({@code uq_member_email}, {@code uq_book_isbn}), never a 500.
 *
 * <p>Deterministic variant: a blocker transaction inserts the duplicate but does not commit. The request's existence
 * check cannot see it, its INSERT then waits in the unique check on the blocker's transaction; once that wait is
 * observed the blocker commits (request gets 409) or rolls back (request gets 201).
 */
class UniqueConstraintRaceIT extends AbstractAcceptanceIT {

    private static final String EMAIL_CONFLICT_AZ = "Bu e-poçt ünvanı ilə üzv artıq mövcuddur";
    private static final String ISBN_CONFLICT_AZ = "Bu ISBN ilə kitab artıq mövcuddur";

    @Test
    void duplicateEmailCaughtByTheUniqueConstraintIs409() throws Exception {
        Response response;
        try (LockBlocker blocker = new LockBlocker(DATABASE); Workers workers = new Workers(1)) {
            blocker.execute("INSERT INTO member (full_name, email) VALUES ('First', 'race@example.az')");
            Future<Response> creating = workers.submit(() -> api.createMember("Second", "RACE@Example.az"));
            blocker.awaitWaiters(1, List.of(creating));
            blocker.commit();
            response = workers.result(creating);
        }

        assertProblem(response, 409, "MEMBER_EMAIL_ALREADY_EXISTS", EMAIL_CONFLICT_AZ);
        assertThat(db.queryStrings("SELECT full_name FROM member")).containsExactly("First");
    }

    @Test
    void emailFreedByARolledBackInsertCanBeRegistered() throws Exception {
        Response response;
        try (LockBlocker blocker = new LockBlocker(DATABASE); Workers workers = new Workers(1)) {
            blocker.execute("INSERT INTO member (full_name, email) VALUES ('First', 'race@example.az')");
            Future<Response> creating = workers.submit(() -> api.createMember("Second", "race@example.az"));
            blocker.awaitWaiters(1, List.of(creating));
            blocker.rollback();
            response = workers.result(creating);
        }

        assertThat(response.status()).as("%s", response).isEqualTo(201);
        assertThat(db.queryStrings("SELECT full_name FROM member")).containsExactly("Second");
    }

    @Test
    void duplicateIsbnCaughtByTheUniqueConstraintIs409() throws Exception {
        long author = db.author("A");
        Response response;
        try (LockBlocker blocker = new LockBlocker(DATABASE); Workers workers = new Workers(1)) {
            blocker.execute("WITH first AS (INSERT INTO book (title, isbn, total_copies, available_copies) "
                    + "VALUES ('First', '978-9952-34-123-X', 1, 1) RETURNING id) "
                    + "INSERT INTO book_author (book_id, author_id) SELECT id, ? FROM first", author);
            Future<Response> creating = workers.submit(() -> api.post("/api/books", "{\"title\":\"Second\","
                    + "\"authorIds\":[" + author + "],\"isbn\":\"978-9952-34-123-X\",\"totalCopies\":2}"));
            blocker.awaitWaiters(1, List.of(creating));
            blocker.commit();
            response = workers.result(creating);
        }

        assertProblem(response, 409, "BOOK_ISBN_ALREADY_EXISTS", ISBN_CONFLICT_AZ);
        assertThat(db.queryStrings("SELECT title FROM book")).containsExactly("First");
    }

    @Test
    void twoThreadsRegisteringTheSameEmailYieldOne201AndOne409() throws Exception {
        CyclicBarrier start = new CyclicBarrier(2);
        List<Response> responses;
        try (Workers workers = new Workers(2)) {
            List<Future<Response>> futures = List.of(
                    workers.submit(() -> {
                        start.await(30, TimeUnit.SECONDS);
                        return api.createMember("Lower", "same@example.az");
                    }),
                    workers.submit(() -> {
                        start.await(30, TimeUnit.SECONDS);
                        return api.createMember("Upper", "SAME@EXAMPLE.AZ");
                    }));
            responses = workers.results(futures);
        }

        assertNoServerErrors(responses);
        assertThat(countStatus(responses, 201)).as("%s", responses).isEqualTo(1);
        responses.stream().filter(r -> r.status() != 201)
                .forEach(r -> assertProblem(r, 409, "MEMBER_EMAIL_ALREADY_EXISTS", EMAIL_CONFLICT_AZ));
        assertThat(db.countRows("member")).isEqualTo(1);
    }
}
