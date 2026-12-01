package az.library.management.acceptance;

import az.library.management.support.AbstractAcceptanceIT;
import az.library.management.support.ApiClient.Response;
import az.library.management.support.Db.BookState;
import az.library.management.support.Db.MemberState;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.util.List;

import static az.library.management.support.ApiClient.json;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * PATCH /api/books/{id} and PATCH /api/members/{id} over real HTTP against PostgreSQL: only the sent fields change,
 * the rules and error codes are the same as for PUT, and a GET afterwards shows the stored result.
 */
class PatchEndpointsIT extends AbstractAcceptanceIT {

    private static final String ISBN_A = "978-9952-34-123-4";
    private static final String ISBN_B = "978-9952-34-999-1";

    // ============================================================================================ books

    @Test
    void patchingTheTitleThenGetShowsTheNewTitleAndEverythingElseUnchanged() {
        long book = db.book("Old title", "Author", ISBN_A, 5, 5, false);
        db.activeLoan(book, db.member());
        db.activeLoan(book, db.member());

        Response patched = api.patch("/api/books/" + book, json("title", "  New title  "));
        assertThat(patched.status()).as("%s", patched).isEqualTo(200);

        JsonNode body = api.getBook(book).json();
        assertThat(body.path("title").asString()).isEqualTo("New title");
        assertThat(body.path("isbn").asString()).isEqualTo(ISBN_A);
        assertThat(body.path("authors").get(0).path("fullName").asString()).isEqualTo("Author");
        assertThat(body.path("totalCopies").asInt()).isEqualTo(5);
        assertThat(body.path("availableCopies").asInt()).isEqualTo(3);
        assertThat(db.bookState(book)).isEqualTo(new BookState(book, "New title", "Author", ISBN_A, 5, 3, false));
    }

    @Test
    void patchingAuthorsOrIsbnAloneChangesOnlyThatFieldAndNullKeepsTheIsbn() {
        long book = db.book("Title", "Old author", ISBN_A, 2, 2, false);
        long newAuthor = db.author("New author");

        Response authors = api.patch("/api/books/" + book, "{\"authorIds\":[" + newAuthor + "," + newAuthor + "]}");
        assertThat(authors.status()).as("duplicate ids are ignored like in PUT: %s", authors).isEqualTo(200);
        assertThat(authors.json().path("authors")).hasSize(1);
        assertThat(db.bookState(book)).isEqualTo(new BookState(book, "Title", "New author", ISBN_A, 2, 2, false));

        Response isbn = api.patch("/api/books/" + book, json("isbn", ISBN_B));
        assertThat(isbn.status()).as("%s", isbn).isEqualTo(200);
        assertThat(db.bookState(book)).isEqualTo(new BookState(book, "Title", "New author", ISBN_B, 2, 2, false));

        Response sameIsbn = api.patch("/api/books/" + book, json("isbn", ISBN_B));
        assertThat(sameIsbn.status()).as("the book's own ISBN is not a duplicate: %s", sameIsbn).isEqualTo(200);

        Response nullIsbn = api.patch("/api/books/" + book, json("isbn", null));
        assertThat(nullIsbn.status()).as("%s", nullIsbn).isEqualTo(200);
        assertThat(api.getBook(book).json().path("isbn").asString()).as("PATCH never removes the ISBN").isEqualTo(ISBN_B);
    }

    @Test
    void emptyBodyIs200WithTheUnchangedBook() {
        long book = db.book("Title", "Author", ISBN_A, 2, 2, false);
        BookState before = db.bookState(book);

        Response response = api.patch("/api/books/" + book, "{}");

        assertThat(response.status()).as("%s", response).isEqualTo(200);
        assertThat(response.json().path("title").asString()).isEqualTo("Title");
        assertThat(response.json().path("isbn").asString()).isEqualTo(ISBN_A);
        assertThat(db.bookState(book)).isEqualTo(before);
    }

    @Test
    void patchOnAnArchivedBookBehavesExactlyLikePut() {
        long viaPut = db.book("Put", "Author", null, 1, 1, true);
        long viaPatch = db.book("Patch", "Author", null, 1, 1, true);
        long author = db.authorNamed("Author");

        Response put = api.updateBook(viaPut, "Put edited", List.of(author), null);
        Response patch = api.patch("/api/books/" + viaPatch, json("title", "Patch edited"));

        assertThat(patch.status()).as("PUT %s / PATCH %s", put, patch).isEqualTo(put.status()).isEqualTo(200);
        assertThat(patch.code()).isEqualTo(put.code());
        assertThat(patch.json().path("archived").asBoolean()).isTrue();
        assertThat(db.bookState(viaPatch)).isEqualTo(new BookState(viaPatch, "Patch edited", "Author", null, 1, 1, true));
    }

    @Test
    void invalidBookPatchesGetTheSameErrorsAsPutAndChangeNothing() {
        long book = db.book("Title", "Author", ISBN_A, 2, 2, false);
        db.book("Other", "Author", ISBN_B, 1, 1, false);
        BookState before = db.bookState(book);
        String path = "/api/books/" + book;

        Response blank = api.patch(path, json("title", "   "));
        assertError(blank, 400, "VALIDATION_FAILED", null);
        assertThat(blank.fieldError("title")).isEqualTo("Boş ola bilməz");
        Response noAuthors = api.patch(path, "{\"authorIds\":[]}");
        assertError(noAuthors, 400, "VALIDATION_FAILED", null);
        assertThat(noAuthors.fieldError("authorIds")).isEqualTo("Uzunluq və ya element sayı 1 ilə 10 arasında olmalıdır");
        assertError(api.patch(path, json("isbn", "12-AB")), 400, "VALIDATION_FAILED", null);
        assertError(api.patch(path, "{\"authorIds\":[999999]}"), 404, "AUTHOR_NOT_FOUND", "Müəllif tapılmadı");
        assertError(api.patch(path, json("isbn", ISBN_B)), 409, "BOOK_ISBN_ALREADY_EXISTS", ISBN_CONFLICT_AZ);
        assertError(api.patch(path, "{\"totalCopies\":99}"), 400, "MALFORMED_REQUEST", null);
        assertError(api.patch(path, "{\"archived\":true}"), 400, "MALFORMED_REQUEST", null);
        assertError(api.patch("/api/books/999999", "{}"), 404, "BOOK_NOT_FOUND", BOOK_NOT_FOUND_AZ);

        assertThat(db.bookState(book)).isEqualTo(before);
    }

    @Test
    void onlyALibrarianMayPatchABook() {
        long book = db.book("Title", "Author", null, 1, 1, false);
        long member = db.member();
        BookState before = db.bookState(book);

        assertError(api.anonymous().patch("/api/books/" + book, json("title", "X")), 401, "UNAUTHORIZED", null);
        assertError(api.asMember(member).patch("/api/books/" + book, json("title", "X")), 403, "FORBIDDEN", null);
        assertThat(db.bookState(book)).isEqualTo(before);
    }

    // ============================================================================================ members

    @Test
    void patchingTheEmailThenGetShowsItLowerCaseAndTheNameUnchanged() {
        long member = db.member("Aysel Məmmədova", "aysel@example.az", false);

        Response patched = api.patch("/api/members/" + member, json("email", "Aysel.New@Example.AZ"));
        assertThat(patched.status()).as("%s", patched).isEqualTo(200);

        JsonNode body = api.getMember(member).json();
        assertThat(body.path("email").asString()).isEqualTo("aysel.new@example.az");
        assertThat(body.path("fullName").asString()).isEqualTo("Aysel Məmmədova");
        assertThat(body.path("active").asBoolean()).as("PATCH does not reactivate").isFalse();
        assertThat(db.memberState(member))
                .isEqualTo(new MemberState(member, "Aysel Məmmədova", "aysel.new@example.az", false));
    }

    @Test
    void duplicateEmailIsTheSame409AsPutAlsoWhenOnlyTheCaseDiffers() {
        db.member("Aysel", "aysel@example.az", true);
        long other = db.member("Other", "other@example.az", true);
        MemberState before = db.memberState(other);

        Response put = api.updateMember(other, "Other", "Aysel@example.az");
        Response patch = api.patch("/api/members/" + other, json("email", "Aysel@example.az"));

        assertError(put, 409, "MEMBER_EMAIL_ALREADY_EXISTS", EMAIL_CONFLICT_AZ);
        assertError(patch, 409, "MEMBER_EMAIL_ALREADY_EXISTS", EMAIL_CONFLICT_AZ);
        assertThat(db.memberState(other)).isEqualTo(before);

        Response own = api.patch("/api/members/" + other, json("email", "OTHER@Example.az"));
        assertThat(own.status()).as("the member's own e-mail in another case is allowed: %s", own).isEqualTo(200);
        assertThat(db.memberState(other)).isEqualTo(before);
    }

    @Test
    void invalidMemberPatchesAre400Or404AndChangeNothing() {
        long member = db.member("Name", "name@example.az", true);
        MemberState before = db.memberState(member);
        String path = "/api/members/" + member;

        assertError(api.patch(path, json("fullName", " ")), 400, "VALIDATION_FAILED", null);
        assertError(api.patch(path, json("email", "")), 400, "VALIDATION_FAILED", null);
        assertError(api.patch(path, json("email", "not-an-email")), 400, "VALIDATION_FAILED", null);
        assertError(api.patch(path, "{\"active\":false}"), 400, "MALFORMED_REQUEST", null);
        assertError(api.patch("/api/members/999999", "{}"), 404, "MEMBER_NOT_FOUND", MEMBER_NOT_FOUND_AZ);
        assertError(api.asMember(member).patch(path, json("fullName", "Me")), 403, "FORBIDDEN", null);

        assertThat(db.memberState(member)).isEqualTo(before);
    }
}
