package az.library.management.acceptance;

import az.library.management.support.AbstractAcceptanceIT;
import az.library.management.support.ApiClient.Response;
import az.library.management.support.Db;
import az.library.management.support.Workers;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Two deletes of the same row at once (a double click). The first delete is played by a JDBC transaction that has
 * deleted the row but not yet committed; the second is a real HTTP request. The second must answer 404, never 500.
 */
class ConcurrentDeleteIT extends AbstractAcceptanceIT {

    @Test
    void secondDeleteOfTheSameBookIs404() throws Exception {
        long book = db.book(1);

        Response second = deleteWhileAnotherDeleteIsRunning("DELETE FROM book WHERE id = ?", book,
                () -> api.deleteBook(book));

        assertError(second, 404, "BOOK_NOT_FOUND", BOOK_NOT_FOUND_AZ);
        assertThat(db.bookRow(book)).isNull();
    }

    @Test
    void secondDeleteOfTheSameMemberIs404() throws Exception {
        long member = db.member();

        Response second = deleteWhileAnotherDeleteIsRunning("DELETE FROM member WHERE id = ?", member,
                () -> api.deleteMember(member));

        assertError(second, 404, "MEMBER_NOT_FOUND", MEMBER_NOT_FOUND_AZ);
        assertThat(db.memberState(member)).isNull();
    }

    @Test
    void secondDeleteOfTheSameAuthorIs404() throws Exception {
        long author = db.author("Author Without Books");

        Response second = deleteWhileAnotherDeleteIsRunning("DELETE FROM author WHERE id = ?", author,
                () -> api.deleteAuthor(author));

        assertError(second, 404, "AUTHOR_NOT_FOUND", "Müəllif tapılmadı");
        assertThat(db.queryLong("SELECT count(*) FROM author WHERE id = ?", author)).isZero();
    }

    /**
     * The first delete runs {@code deleteSql} and keeps its transaction open; the second delete (the HTTP request) is
     * started and must wait for it. Then the first commits, and the response of the second is returned.
     */
    private Response deleteWhileAnotherDeleteIsRunning(String deleteSql, long id, Callable<Response> secondDelete)
            throws Exception {
        try (Connection firstDelete = DATABASE.newConnection(); Workers workers = new Workers(1)) {
            firstDelete.setAutoCommit(false);
            Db.execute(firstDelete, deleteSql, id);
            Future<Response> second = workers.submit(secondDelete);
            db.waitUntilASessionWaitsForALock();

            firstDelete.commit();

            return workers.results(List.of(second)).getFirst();
        }
    }
}
