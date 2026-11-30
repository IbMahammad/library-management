package az.library.management.acceptance;

import az.library.management.support.AbstractAcceptanceIT;
import az.library.management.support.ApiClient.Response;
import az.library.management.support.LockBlocker;
import az.library.management.support.Workers;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;

import static az.library.management.support.ApiClient.json;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Authors and the book-author link over real HTTP and PostgreSQL: CRUD, case-insensitive uniqueness by the database
 * index, the delete rule (only without books), books with several authors, search by author name, and the locks that
 * keep "delete author" and "link a book to that author" from interleaving.
 */
class AuthorIT extends AbstractAcceptanceIT {

    private static final String AUTHOR_NOT_FOUND_AZ = "Müəllif tapılmadı";
    private static final String AUTHOR_ALREADY_EXISTS_AZ = "Bu adla müəllif artıq mövcuddur";
    private static final String AUTHOR_HAS_BOOKS_AZ =
            "Müəllifin kitabları var, ona görə silinə bilməz. Əvvəlcə kitablardan müəllifi çıxarın";

    // ============================================================================================ CRUD

    @Test
    void authorCanBeCreatedReadRenamedListedAndDeleted() {
        Response created = api.createAuthor("  İlyas Əfəndiyev ");
        assertThat(created.status()).as("%s", created).isEqualTo(201);
        long id = created.id();
        assertThat(created.header("Location")).endsWith("/api/authors/" + id);
        assertThat(created.text("fullName")).isEqualTo("İlyas Əfəndiyev");
        assertThat(created.text("createdAt")).isNotNull();
        // Stored stripped but NOT lower-cased: case-insensitivity is the unique index's job.
        assertThat(db.queryStrings("SELECT full_name FROM author WHERE id = ?", id)).containsExactly("İlyas Əfəndiyev");

        assertThat(api.getAuthor(id).text("fullName")).isEqualTo("İlyas Əfəndiyev");

        Response renamed = api.renameAuthor(id, "İlyas Məhəmməd oğlu Əfəndiyev");
        assertThat(renamed.status()).as("%s", renamed).isEqualTo(200);
        assertThat(db.queryStrings("SELECT full_name FROM author WHERE id = ?", id))
                .containsExactly("İlyas Məhəmməd oğlu Əfəndiyev");

        long other = api.createAuthor("Qurban Səid").id();
        assertThat(ids(api.get("/api/authors"))).containsExactly(id, other);
        assertThat(ids(api.get("/api/authors?q=" + enc("MƏHƏMMƏD")))).containsExactly(id);
        assertThat(ids(api.get("/api/authors?q=" + enc("50%")))).isEmpty();

        Response deleted = api.deleteAuthor(id);
        assertThat(deleted.status()).as("%s", deleted).isEqualTo(204);
        assertThat(deleted.body()).isEmpty();
        assertProblem(api.getAuthor(id), 404, "AUTHOR_NOT_FOUND", AUTHOR_NOT_FOUND_AZ);
        assertProblem(api.deleteAuthor(id), 404, "AUTHOR_NOT_FOUND", AUTHOR_NOT_FOUND_AZ);
        assertProblem(api.renameAuthor(id, "X"), 404, "AUTHOR_NOT_FOUND", AUTHOR_NOT_FOUND_AZ);
    }

    @Test
    void sameNameWithDifferentCaseIs409FromTheDatabaseIndex() {
        long qurban = api.createAuthor("Qurban Səid").id();
        long other = api.createAuthor("Yusif Vəzir Çəmənzəminli").id();

        assertProblem(api.createAuthor("qurban səid"), 409, "AUTHOR_ALREADY_EXISTS", AUTHOR_ALREADY_EXISTS_AZ);
        assertProblem(api.createAuthor("  QURBAN Səid "), 409, "AUTHOR_ALREADY_EXISTS", AUTHOR_ALREADY_EXISTS_AZ);
        assertProblem(api.renameAuthor(other, "qurban SƏID"), 409, "AUTHOR_ALREADY_EXISTS", AUTHOR_ALREADY_EXISTS_AZ);

        assertThat(db.queryStrings("SELECT full_name FROM author ORDER BY id"))
                .as("nothing written").containsExactly("Qurban Səid", "Yusif Vəzir Çəmənzəminli");
        Response ownNameNewCase = api.renameAuthor(qurban, "QURBAN SƏID");
        assertThat(ownNameNewCase.status()).as("renaming to a new spelling of its own name: %s", ownNameNewCase)
                .isEqualTo(200);
    }

    @Test
    void membersMayReadAuthorsButNotWriteThem() {
        long author = db.author("İsmayıl Şıxlı");
        long member = db.member();

        assertThat(api.asMember(member).getAuthor(author).status()).isEqualTo(200);
        assertThat(api.asMember(member).get("/api/authors").status()).isEqualTo(200);
        assertProblem(api.asMember(member).createAuthor("X"), 403, "FORBIDDEN", null);
        assertProblem(api.asMember(member).renameAuthor(author, "X"), 403, "FORBIDDEN", null);
        assertProblem(api.asMember(member).deleteAuthor(author), 403, "FORBIDDEN", null);
        assertProblem(api.anonymous().get("/api/authors"), 401, "UNAUTHORIZED", null);
    }

    // ============================================================================================ delete rule

    @Test
    void authorWithBooksCannotBeDeletedUntilTheBooksNoLongerReferToIt() {
        long author = db.author("Naməlum Müəllif");
        long replacement = db.author("Başqa Müəllif");
        long book = api.createBook("Köhnə kataloq", 1, author).id();

        assertProblem(api.deleteAuthor(author), 409, "AUTHOR_HAS_BOOKS", AUTHOR_HAS_BOOKS_AZ);
        assertThat(api.getAuthor(author).status()).as("still present").isEqualTo(200);

        assertThat(api.updateBook(book, "Köhnə kataloq", List.of(replacement), null).status()).isEqualTo(200);
        assertThat(api.deleteAuthor(author).status()).isEqualTo(204);
        assertThat(db.queryLong("SELECT count(*) FROM author WHERE id = ?", author)).isZero();
    }

    @Test
    void deletingTheLastBookOfAnAuthorFreesTheAuthor() {
        long author = db.author("Naməlum Müəllif");
        long book = api.createBook("Typo", 1, author).id();

        assertThat(api.deleteBook(book).status()).isEqualTo(204);

        // fk_book_author_book is ON DELETE CASCADE, so the link went with the book.
        assertThat(api.deleteAuthor(author).status()).isEqualTo(204);
    }

    // ============================================================================================ books with authors

    @Test
    void unknownAuthorIdOnBookCreateIs404AndNothingIsCreated() {
        long known = db.author("Qurban Səid");

        Response response = api.post("/api/books", json("title", "T", "authorIds", List.of(known, 999_999L),
                "totalCopies", 1));

        assertProblem(response, 404, "AUTHOR_NOT_FOUND", AUTHOR_NOT_FOUND_AZ);
        assertThat(db.countRows("book")).isZero();
        assertThat(db.countRows("book_author")).isZero();
    }

    @Test
    void bookWithTwoAuthorsListsBothOrderedByIdAndFollowsRenames() {
        long qurban = db.author("Qurban Səid");
        long yusif = db.author("Yusif Vəzir Çəmənzəminli");

        // Out of order and with a duplicate: the duplicate is ignored, the response is ordered by id.
        Response created = api.post("/api/books", json("title", "Əli və Nino", "authorIds", List.of(yusif, qurban, yusif),
                "totalCopies", 2));

        assertThat(created.status()).as("%s", created).isEqualTo(201);
        long book = created.id();
        assertThat(authorIds(created)).containsExactly(qurban, yusif);
        assertThat(authorNames(created)).containsExactly("Qurban Səid", "Yusif Vəzir Çəmənzəminli");
        assertThat(created.json().has("author")).as("the old text field is gone").isFalse();
        assertThat(db.queryLong("SELECT count(*) FROM book_author WHERE book_id = ?", book)).isEqualTo(2);

        api.renameAuthor(qurban, "Qurban Səid (təxəllüs)");
        assertThat(authorNames(api.getBook(book))).containsExactly("Qurban Səid (təxəllüs)", "Yusif Vəzir Çəmənzəminli");

        Response edited = api.updateBook(book, "Əli və Nino", List.of(yusif), null);
        assertThat(edited.status()).as("%s", edited).isEqualTo(200);
        assertThat(authorIds(edited)).as("replaced, not added").containsExactly(yusif);
        assertThat(db.queryLong("SELECT count(*) FROM book_author WHERE book_id = ?", book)).isOne();
    }

    @Test
    void listingAPageOfBooksReturnsEveryBooksAuthors() {
        // More books than one page and than one fetch batch would need with N+1; the result must still be complete.
        long shared = db.author("Ortaq Müəllif");
        for (int i = 0; i < 30; i++) {
            long book = db.book("Kitab " + i, "Müəllif " + i, null, 1, 1, false);
            db.linkAuthor(book, shared);
        }

        Response page = api.get("/api/books?size=25");

        assertThat(page.status()).as("%s", page).isEqualTo(200);
        assertThat(page.json().path("content")).hasSize(25);
        for (JsonNode book : page.json().path("content")) {
            assertThat(book.path("authors")).as("authors of book %s", book.path("id")).hasSize(2);
        }
    }

    @Test
    void bookSearchMatchesAuthorNamesIncludingAzerbaijaniLetters() {
        long nino = db.book("Əli və Nino", "Qurban Səid", null, 1, 1, false);
        db.linkAuthor(nino, db.author("Yusif Vəzir Çəmənzəminli"));
        long olum = db.book("Ölüm hökmü", "İlyas Əfəndiyev", null, 1, 1, false);
        long kur = db.book("Dəli Kür", "İsmayıl Şıxlı", null, 1, 1, false);

        assertThat(searchBooks("ilyas")).as("İ (capital dotted I) is matched by a plain i").containsExactly(olum);
        assertThat(searchBooks("Əfəndiyev")).as("Ə matches ə").containsExactly(olum);
        assertThat(searchBooks("şıxlı")).containsExactly(kur);
        assertThat(searchBooks("yusif")).as("second author").containsExactly(nino);
        assertThat(searchBooks("qurban")).as("first author").containsExactly(nino);
        // Both authors of "Əli və Nino" contain an "s": the book must still appear once (EXISTS, not JOIN).
        Response both = api.get("/api/books?q=s");
        assertThat(ids(both)).containsExactly(nino, olum, kur);
        assertThat(both.json().path("totalElements").asLong()).isEqualTo(3);
        assertThat(api.asMember(db.member()).get("/api/books?q=ilyas").json().path("totalElements").asLong()).isOne();
    }

    // ============================================================================================ races

    @Test
    void deleteWaitsForABookBeingLinkedToTheAuthorAndThenRefuses() throws Exception {
        long author = db.author("Naməlum Müəllif");
        long book = db.book(1);
        Response response;
        try (LockBlocker blocker = new LockBlocker(DATABASE); Workers workers = new Workers(1)) {
            // An uncommitted link: its foreign-key check holds FOR KEY SHARE on the author row.
            blocker.execute("INSERT INTO book_author (book_id, author_id) VALUES (?, ?)", book, author);
            Future<Response> deleting = workers.submit(() -> api.deleteAuthor(author));
            blocker.awaitWaiters(1, List.of(deleting));
            blocker.commit();
            response = workers.result(deleting);
        }

        // The delete's FOR UPDATE waited, then its check saw the committed link.
        assertProblem(response, 409, "AUTHOR_HAS_BOOKS", AUTHOR_HAS_BOOKS_AZ);
        assertThat(db.queryLong("SELECT count(*) FROM author WHERE id = ?", author)).isOne();
    }

    @Test
    void linkingWaitsForAnAuthorBeingDeletedAndThenReports404() throws Exception {
        long author = db.author("Naməlum Müəllif");
        Response response;
        try (LockBlocker blocker = new LockBlocker(DATABASE); Workers workers = new Workers(1)) {
            blocker.execute("DELETE FROM author WHERE id = ?", author);
            Future<Response> creating = workers.submit(() -> api.createBook("T", 1, author));
            blocker.awaitWaiters(1, List.of(creating));
            blocker.commit();
            response = workers.result(creating);
        }

        // The FOR KEY SHARE lock waited; after the commit the row is gone, so the book is refused cleanly (not a 500).
        assertProblem(response, 404, "AUTHOR_NOT_FOUND", AUTHOR_NOT_FOUND_AZ);
        assertThat(db.countRows("book")).isZero();
    }

    // ============================================================================================ helpers

    private List<Long> searchBooks(String q) {
        return ids(api.get("/api/books?size=100&q=" + enc(q)));
    }

    private static List<Long> ids(Response page) {
        assertThat(page.status()).as("%s", page).isEqualTo(200);
        List<Long> ids = new ArrayList<>();
        for (JsonNode item : page.json().path("content")) {
            ids.add(item.path("id").asLong());
        }
        return ids;
    }

    private static List<Long> authorIds(Response book) {
        List<Long> ids = new ArrayList<>();
        for (JsonNode author : book.json().path("authors")) {
            ids.add(author.path("id").asLong());
        }
        return ids;
    }

    private static List<String> authorNames(Response book) {
        List<String> names = new ArrayList<>();
        for (JsonNode author : book.json().path("authors")) {
            names.add(author.path("fullName").asString());
        }
        return names;
    }

    private static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
