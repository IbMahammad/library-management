package az.library.management.acceptance;

import az.library.management.support.AbstractAcceptanceIT;
import az.library.management.support.ApiClient.Response;
import az.library.management.support.Db.AdjustmentRow;
import az.library.management.support.Db.BookRow;
import az.library.management.support.Db.BookState;
import az.library.management.support.Db.MemberState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static az.library.management.support.ApiClient.json;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Administrator features over real HTTP, each request followed by a database check on a fresh connection: book
 * metadata edits, archive/reactivate, member edits and deactivation, stock adjustments with their history, deletes
 * guarded by history, search and filters, and the new borrow rules with their precedence.
 */
class AdminFeaturesIT extends AbstractAcceptanceIT {

    private static final String MALFORMED_AZ =
            "Sorğunun gövdəsi oxuna bilmədi: JSON formatı səhvdir, naməlum sahə və ya yanlış tipli dəyər var";
    private static final String VALIDATION_FAILED_AZ = "Sorğunun məlumatları yoxlamadan keçmədi";
    private static final String UNKNOWN_FIELD_AZ = "Naməlum və ya server tərəfindən təyin olunan sahədir; sorğuda göndərilə bilməz";
    private static final String ISBN_A = "978-9952-34-123-4";
    private static final String ISBN_B = "978-9952-34-999-1";

    // ============================================================================================ book metadata

    @Test
    void editingBookMetadataKeepsStockAndTheArchivedFlag() {
        long book = db.book("Old title", "Old author", ISBN_A, 5, 5, true);
        long newAuthor = db.author("New author");
        db.activeLoan(book, db.member());
        db.activeLoan(book, db.member());

        Response response = api.updateBook(book, "  New title  ", List.of(newAuthor), ISBN_B);

        assertThat(response.status()).as("%s", response).isEqualTo(200);
        JsonNode body = response.json();
        assertThat(body.path("id").asLong()).isEqualTo(book);
        assertThat(body.path("title").asString()).isEqualTo("New title");
        assertThat(body.path("authors")).hasSize(1);
        assertThat(body.path("authors").get(0).path("id").asLong()).isEqualTo(newAuthor);
        assertThat(body.path("authors").get(0).path("fullName").asString()).isEqualTo("New author");
        assertThat(body.path("isbn").asString()).isEqualTo(ISBN_B);
        assertThat(body.path("totalCopies").asInt()).isEqualTo(5);
        assertThat(body.path("availableCopies").asInt()).isEqualTo(3);
        assertThat(body.path("archived").asBoolean()).isTrue();
        assertThat(db.bookState(book)).isEqualTo(new BookState(book, "New title", "New author", ISBN_B, 5, 3, true));
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"availableCopies\":9", "\"totalCopies\":9", "\"archived\":false", "\"id\":99"})
    void serverOwnedFieldsInABookEditAre400AndChangeNothing(String extra) {
        long book = db.book("Title", "Author", ISBN_A, 2, 2, true);
        long otherAuthor = db.author("Changed");
        BookState before = db.bookState(book);

        Response response = api.put("/api/books/" + book, "{\"title\":\"Changed\",\"authorIds\":[" + otherAuthor
                + "],\"isbn\":\"" + ISBN_B + "\"," + extra + "}");

        assertError(response, 400, "MALFORMED_REQUEST", MALFORMED_AZ);
        assertThat(response.fieldError(extra.substring(1, extra.indexOf('"', 1)))).isEqualTo(UNKNOWN_FIELD_AZ);
        assertThat(db.bookState(book)).isEqualTo(before);
    }

    @Test
    void invalidBookEditsAre400AndChangeNothing() {
        long book = db.book("Title", "Author", ISBN_A, 2, 2, false);
        List<Long> author = List.of(db.authorNamed("Author"));
        BookState before = db.bookState(book);

        Response blank = api.updateBook(book, " ", author, null);
        assertError(blank, 400, "VALIDATION_FAILED", VALIDATION_FAILED_AZ);
        assertThat(blank.fieldError("title")).isEqualTo("Boş ola bilməz");
        Response badIsbn = api.updateBook(book, "Title", author, "12-AB");
        assertError(badIsbn, 400, "VALIDATION_FAILED", VALIDATION_FAILED_AZ);
        assertThat(badIsbn.fieldError("isbn")).isNotNull();
        Response noAuthors = api.updateBook(book, "Title", List.of(), null);
        assertError(noAuthors, 400, "VALIDATION_FAILED", VALIDATION_FAILED_AZ);
        assertThat(noAuthors.fieldError("authorIds")).isEqualTo("Uzunluq və ya element sayı 1 ilə 10 arasında olmalıdır");
        assertError(api.updateBook(book, "Title", List.of(999_999L), null), 404, "AUTHOR_NOT_FOUND", "Müəllif tapılmadı");
        assertError(api.updateBook(999_999, "Title", author, null), 404, "BOOK_NOT_FOUND", BOOK_NOT_FOUND_AZ);

        assertThat(db.bookState(book)).isEqualTo(before);
    }

    @Test
    void omittedOrNullIsbnRemovesItAndFreesItForAnotherBook() {
        long first = db.book("First", "A", ISBN_A, 1, 1, false);
        long second = db.book("Second", "B", ISBN_B, 1, 1, false);
        List<Long> authorA = List.of(db.authorNamed("A"));
        List<Long> authorB = List.of(db.authorNamed("B"));

        Response omitted = api.updateBook(first, "First", authorA, null); // isbn not in the body
        assertThat(omitted.status()).as("%s", omitted).isEqualTo(200);
        assertThat(omitted.json().path("isbn").isNull()).isTrue();
        assertThat(db.bookState(first).isbn()).isNull();

        Response explicitNull = api.put("/api/books/" + second,
                json("title", "Second", "authorIds", authorB, "isbn", null));
        assertThat(explicitNull.status()).as("%s", explicitNull).isEqualTo(200);
        assertThat(db.bookState(second).isbn()).isNull();

        Response reuse = api.updateBook(second, "Second", authorB, ISBN_A);
        assertThat(reuse.status()).as("the removed ISBN is free again: %s", reuse).isEqualTo(200);
        assertThat(db.bookState(second).isbn()).isEqualTo(ISBN_A);
    }

    /**
     * A value made only of Unicode spaces (EM SPACE, IDEOGRAPHIC SPACE) is blank too. @NotBlank already rejects it:
     * Hibernate Validator checks String.isBlank(), the same rule strip() uses, so a name can never become "" after
     * strip(). This test keeps it that way (otherwise: author CHECK violation and 500, or an empty name stored).
     */
    @ParameterizedTest
    @ValueSource(strings = {"\u2003", "\u3000", " \u3000\t"})
    void namesMadeOnlyOfUnicodeSpacesAre400(String spaces) {
        long author = db.authorNamed("A");
        long book = db.book("Title", "A", null, 2, 2, false);
        long member = db.member("Member", "member@example.az", true);

        List<Response> invalid = List.of(
                api.createAuthor(spaces),
                api.renameAuthor(author, spaces),
                api.post("/api/books", json("title", spaces, "authorIds", List.of(author), "totalCopies", 1)),
                api.updateBook(book, spaces, List.of(author), null),
                api.createMember(spaces, "new@example.az"),
                api.updateMember(member, spaces, "member@example.az"),
                api.adjustStock(book, "ADD", 1, spaces));
        for (Response response : invalid) {
            assertError(response, 400, "VALIDATION_FAILED", VALIDATION_FAILED_AZ);
            assertThat(response.json().path("errors").size()).as("one error in %s", response).isOne();
            assertThat(response.json().path("errors").get(0).path("message").asString()).isEqualTo("Boş ola bilməz");
        }

        assertThat(db.countRows("author")).as("no author stored").isOne();
        assertThat(db.countRows("book")).as("no book stored").isOne();
        assertThat(db.countRows("member")).as("no member stored").isOne();
        assertThat(db.bookState(book).title()).isEqualTo("Title");
        assertThat(db.memberState(member).fullName()).isEqualTo("Member");
        assertThat(db.adjustments(book)).isEmpty();
    }

    /** BookService.create has no pre-check: the unique constraint uq_book_isbn alone must give the 409. */
    @Test
    void duplicateIsbnOnCreateIs409AndNoSecondBookIsStored() {
        long author = db.authorNamed("A");
        db.book("First", "A", ISBN_A, 1, 1, false);

        Response duplicate = api.post("/api/books",
                json("title", "Second", "authorIds", List.of(author), "isbn", ISBN_A, "totalCopies", 1));

        assertError(duplicate, 409, "BOOK_ISBN_ALREADY_EXISTS", ISBN_CONFLICT_AZ);
        assertThat(db.countRows("book")).isOne();
    }

    @Test
    void duplicateIsbnOnEditIs409ButKeepingTheOwnIsbnIsAllowed() {
        long first = db.book("First", "A", ISBN_A, 1, 1, false);
        long second = db.book("Second", "B", ISBN_B, 1, 1, false);
        List<Long> authorA = List.of(db.authorNamed("A"));
        List<Long> authorB = List.of(db.authorNamed("B"));
        BookState secondBefore = db.bookState(second);

        Response duplicate = api.updateBook(second, "Renamed", authorB, ISBN_A);
        assertError(duplicate, 409, "BOOK_ISBN_ALREADY_EXISTS", ISBN_CONFLICT_AZ);
        assertThat(db.bookState(second)).as("nothing written").isEqualTo(secondBefore);

        Response own = api.updateBook(first, "First edition", authorA, ISBN_A);
        assertThat(own.status()).as("own row is excluded from the check: %s", own).isEqualTo(200);
        assertThat(db.bookState(first).title()).isEqualTo("First edition");
    }

    // ============================================================================================ archive

    @Test
    void archivedBookCannotBeBorrowedButItsLoanCanBeReturned() {
        long book = db.book(2);
        long loan = db.activeLoan(book, db.member());
        long borrower = db.member();

        Response archived = api.archiveBook(book);
        assertThat(archived.status()).as("%s", archived).isEqualTo(200);
        assertThat(archived.json().path("archived").asBoolean()).isTrue();
        assertThat(archived.json().path("availableCopies").asInt()).isEqualTo(1);
        Response again = api.archiveBook(book);
        assertThat(again.status()).as("idempotent: %s", again).isEqualTo(200);
        assertThat(again.json().path("archived").asBoolean()).isTrue();

        assertError(api.borrow(book, borrower), 409, "BOOK_ARCHIVED", BOOK_ARCHIVED_AZ);
        assertError(api.post("/api/loans", json("bookId", book, "memberId", borrower), "en"),
                409, "BOOK_ARCHIVED", BOOK_ARCHIVED_EN);
        assertThat(db.countActiveLoans(borrower)).isZero();
        assertThat(db.bookRow(book)).as("rejected borrow wrote nothing").isEqualTo(new BookRow(book, 2, 1));

        Response returned = api.returnLoan(loan);
        assertThat(returned.status()).as("%s", returned).isEqualTo(200);
        assertThat(db.loan(loan).status()).isEqualTo("RETURNED");
        assertThat(db.bookState(book)).satisfies(state -> {
            assertThat(state.availableCopies()).as("copy back on the shelf").isEqualTo(2);
            assertThat(state.archived()).as("return does not unarchive").isTrue();
        });
    }

    /** An archived book does not exist for a member (GET is 404), so borrowing it is 404 too; a librarian gets 409. */
    @Test
    void aMemberBorrowingAnArchivedBookGets404LikeOnGetButALibrarianGets409() {
        long book = db.archivedBook(1);
        long member = db.member();

        assertError(api.asMember(member).getBook(book), 404, "BOOK_NOT_FOUND", BOOK_NOT_FOUND_AZ);
        assertError(api.asMember(member).borrow(book, member), 404, "BOOK_NOT_FOUND", BOOK_NOT_FOUND_AZ);
        assertError(api.borrow(book, member), 409, "BOOK_ARCHIVED", BOOK_ARCHIVED_AZ);
        assertThat(db.loans()).isEmpty();
    }

    @Test
    void reactivatedBookCanBeBorrowedAgain() {
        long book = db.archivedBook(1);
        long member = db.member();
        assertError(api.borrow(book, member), 409, "BOOK_ARCHIVED", BOOK_ARCHIVED_AZ);

        Response reactivated = api.reactivateBook(book);
        assertThat(reactivated.status()).as("%s", reactivated).isEqualTo(200);
        assertThat(reactivated.json().path("archived").asBoolean()).isFalse();
        assertThat(api.reactivateBook(book).status()).as("idempotent").isEqualTo(200);
        assertThat(db.bookState(book).archived()).isFalse();

        Response borrowed = api.borrow(book, member);
        assertThat(borrowed.status()).as("%s", borrowed).isEqualTo(201);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 1, 0));
    }

    @Test
    void archiveAndReactivateOfAnUnknownBookAre404() {
        assertError(api.archiveBook(999_999), 404, "BOOK_NOT_FOUND", BOOK_NOT_FOUND_AZ);
        assertError(api.reactivateBook(999_999), 404, "BOOK_NOT_FOUND", BOOK_NOT_FOUND_AZ);
        assertThat(db.countRows("book")).isZero();
    }

    @Test
    void bookArchivedIsCheckedBeforeStockAndBeforeTheMemberLimit() {
        long emptyArchived = db.book(1);
        db.activeLoan(emptyArchived, db.member());
        db.execute("UPDATE book SET archived = true WHERE id = " + emptyArchived);
        assertError(api.borrow(emptyArchived, db.member()), 409, "BOOK_ARCHIVED", BOOK_ARCHIVED_AZ);

        long atLimit = db.member();
        for (int i = 0; i < 3; i++) {
            db.activeLoan(db.book(1), atLimit);
        }
        assertError(api.borrow(db.archivedBook(3), atLimit), 409, "BOOK_ARCHIVED", BOOK_ARCHIVED_AZ);
        assertThat(db.countActiveLoans(atLimit)).isEqualTo(3);
    }

    // ============================================================================================ members

    @Test
    void editingMemberDetailsLowerCasesTheEmailAndKeepsTheActiveFlag() {
        long member = db.member("Old Name", "old@example.az", false);

        Response response = api.updateMember(member, "  Aysel Məmmədova ", "Aysel.New@Example.AZ");

        assertThat(response.status()).as("%s", response).isEqualTo(200);
        assertThat(response.json().path("fullName").asString()).isEqualTo("Aysel Məmmədova");
        assertThat(response.json().path("email").asString()).isEqualTo("aysel.new@example.az");
        assertThat(response.json().path("active").asBoolean()).isFalse();
        assertThat(db.memberState(member))
                .isEqualTo(new MemberState(member, "Aysel Məmmədova", "aysel.new@example.az", false));
    }

    @Test
    void invalidMemberEditsAre400Or404AndChangeNothing() {
        long member = db.member("Name", "name@example.az", true);
        MemberState before = db.memberState(member);

        Response active = api.put("/api/members/" + member,
                "{\"fullName\":\"X\",\"email\":\"x@example.az\",\"active\":false}");
        assertError(active, 400, "MALFORMED_REQUEST", MALFORMED_AZ);
        assertThat(active.fieldError("active")).isEqualTo(UNKNOWN_FIELD_AZ);
        Response badEmail = api.updateMember(member, "Name", "not-an-email");
        assertError(badEmail, 400, "VALIDATION_FAILED", VALIDATION_FAILED_AZ);
        assertThat(badEmail.fieldError("email")).isNotNull();
        assertError(api.updateMember(999_999, "Name", "free@example.az"), 404, "MEMBER_NOT_FOUND", MEMBER_NOT_FOUND_AZ);

        assertThat(db.memberState(member)).isEqualTo(before);
    }

    @Test
    void duplicateEmailOnEditIs409ButKeepingTheOwnEmailIsAllowed() {
        long first = db.member("First", "first@example.az", true);
        long second = db.member("Second", "second@example.az", true);
        MemberState secondBefore = db.memberState(second);

        Response duplicate = api.updateMember(second, "Second", "FIRST@example.az");
        assertError(duplicate, 409, "MEMBER_EMAIL_ALREADY_EXISTS", EMAIL_CONFLICT_AZ);
        assertThat(db.memberState(second)).isEqualTo(secondBefore);

        Response own = api.updateMember(first, "First Renamed", "First@Example.az");
        assertThat(own.status()).as("own row is excluded from the check: %s", own).isEqualTo(200);
        assertThat(db.memberState(first)).isEqualTo(new MemberState(first, "First Renamed", "first@example.az", true));
    }

    @Test
    void inactiveMemberCannotBorrowButCanReturnAndReactivationRestoresBorrowing() {
        long member = db.member();
        long book = db.book(3);
        long loan = db.activeLoan(book, member);

        Response deactivated = api.deactivateMember(member);
        assertThat(deactivated.status()).as("%s", deactivated).isEqualTo(200);
        assertThat(deactivated.json().path("active").asBoolean()).isFalse();
        assertThat(api.deactivateMember(member).status()).as("idempotent").isEqualTo(200);
        assertThat(db.memberState(member).active()).isFalse();

        assertError(api.borrow(book, member), 409, "MEMBER_INACTIVE", MEMBER_INACTIVE_AZ);
        assertError(api.post("/api/loans", json("bookId", book, "memberId", member), "en"),
                409, "MEMBER_INACTIVE", MEMBER_INACTIVE_EN);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 3, 2));

        Response returned = api.returnLoan(loan);
        assertThat(returned.status()).as("an inactive member can still return: %s", returned).isEqualTo(200);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 3, 3));

        Response reactivated = api.reactivateMember(member);
        assertThat(reactivated.status()).as("%s", reactivated).isEqualTo(200);
        assertThat(reactivated.json().path("active").asBoolean()).isTrue();
        Response borrowed = api.borrow(book, member);
        assertThat(borrowed.status()).as("%s", borrowed).isEqualTo(201);
        assertThat(db.countActiveLoans(member)).isEqualTo(1);
    }

    @Test
    void deactivateAndReactivateOfAnUnknownMemberAre404() {
        assertError(api.deactivateMember(999_999), 404, "MEMBER_NOT_FOUND", MEMBER_NOT_FOUND_AZ);
        assertError(api.reactivateMember(999_999), 404, "MEMBER_NOT_FOUND", MEMBER_NOT_FOUND_AZ);
    }

    @Test
    void borrowRulePrecedenceWithTheNewRules() {
        long inactive = db.inactiveMember();
        long active = db.member();
        long archived = db.archivedBook(1);

        // member 404 < member inactive < book 404 < book archived
        assertError(api.borrow(archived, 999_999), 404, "MEMBER_NOT_FOUND", MEMBER_NOT_FOUND_AZ);
        assertError(api.borrow(999_999, inactive), 409, "MEMBER_INACTIVE", MEMBER_INACTIVE_AZ);
        assertError(api.borrow(archived, inactive), 409, "MEMBER_INACTIVE", MEMBER_INACTIVE_AZ);
        assertError(api.borrow(999_999, active), 404, "BOOK_NOT_FOUND", BOOK_NOT_FOUND_AZ);
        assertError(api.borrow(archived, active), 409, "BOOK_ARCHIVED", BOOK_ARCHIVED_AZ);
        assertThat(db.countLoans()).isZero();
        assertThat(db.bookRow(archived)).isEqualTo(new BookRow(archived, 1, 1));
    }

    // ============================================================================================ stock

    @Test
    void addAndWithdrawChangeBothColumnsAndRecordTheHistory() {
        long book = db.book(5);
        db.activeLoan(book, db.member()); // 1 copy on loan: total 5, available 4
        Instant addedAt = Instant.parse("2026-11-22T08:30:00Z");
        clock.setInstant(addedAt);

        Response added = api.adjustStock(book, "ADD", 3, "  New delivery  ");

        assertThat(added.status()).as("%s", added).isEqualTo(201);
        JsonNode body = added.json();
        assertThat(body.path("bookId").asLong()).isEqualTo(book);
        assertThat(body.path("type").asString()).isEqualTo("ADD");
        assertThat(body.path("copies").asInt()).isEqualTo(3);
        assertThat(body.path("reason").asString()).isEqualTo("New delivery");
        assertThat(body.path("totalCopiesAfter").asInt()).isEqualTo(8);
        assertThat(body.path("availableCopiesAfter").asInt()).isEqualTo(7);
        assertThat(Instant.parse(body.path("createdAt").asString())).isEqualTo(addedAt);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 8, 7));

        Response withdrawn = api.adjustStock(book, "WITHDRAW", 2, "Damaged");
        assertThat(withdrawn.status()).as("%s", withdrawn).isEqualTo(201);
        assertThat(withdrawn.json().path("totalCopiesAfter").asInt()).isEqualTo(6);
        assertThat(withdrawn.json().path("availableCopiesAfter").asInt()).isEqualTo(5);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 6, 5));

        assertThat(db.adjustments(book)).containsExactly(
                new AdjustmentRow(added.id(), book, "ADD", 3, "New delivery", 8, 7),
                new AdjustmentRow(withdrawn.id(), book, "WITHDRAW", 2, "Damaged", 6, 5));

        Response history = api.stockAdjustments(book);
        assertThat(history.status()).as("%s", history).isEqualTo(200);
        assertThat(history.json().path("totalElements").asLong()).isEqualTo(2);
        assertThat(ids(history)).containsExactly(added.id(), withdrawn.id());
        Response page2 = api.get("/api/books/" + book + "/stock-adjustments?page=1&size=1");
        assertThat(ids(page2)).containsExactly(withdrawn.id());
        assertThat(page2.json().path("content").get(0).path("reason").asString()).isEqualTo("Damaged");
    }

    @Test
    void borrowedCopiesCannotBeWithdrawn() {
        long book = db.book(3);
        db.activeLoan(book, db.member());
        db.activeLoan(book, db.member()); // available 1

        assertError(api.adjustStock(book, "WITHDRAW", 2, "Inventory"), 409, "NOT_ENOUGH_AVAILABLE_COPIES",
                NOT_ENOUGH_AVAILABLE_COPIES_AZ);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 3, 1));
        assertThat(db.adjustments(book)).isEmpty();

        Response last = api.adjustStock(book, "WITHDRAW", 1, "Inventory");
        assertThat(last.status()).as("%s", last).isEqualTo(201);
        assertThat(db.bookRow(book)).as("only the shelf copy left; borrowed ones stay").isEqualTo(new BookRow(book, 2, 0));
    }

    @Test
    void withdrawingEveryCopyLeavesZeroAndBorrowingIsUnavailableUntilCopiesAreAdded() {
        long book = db.book(1);
        long member = db.member();

        Response withdrawn = api.adjustStock(book, "WITHDRAW", 1, "Lost on the shelf");
        assertThat(withdrawn.status()).as("%s", withdrawn).isEqualTo(201);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 0, 0));
        assertThat(api.getBook(book).json().path("totalCopies").asInt()).isZero();

        assertError(api.borrow(book, member), 409, "BOOK_UNAVAILABLE", BOOK_UNAVAILABLE_AZ);
        assertError(api.adjustStock(book, "WITHDRAW", 1, "Again"), 409, "NOT_ENOUGH_AVAILABLE_COPIES",
                NOT_ENOUGH_AVAILABLE_COPIES_AZ);

        assertThat(api.adjustStock(book, "ADD", 1, "Replacement").status()).isEqualTo(201);
        Response borrowed = api.borrow(book, member);
        assertThat(borrowed.status()).as("%s", borrowed).isEqualTo(201);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 1, 0));
    }

    @Test
    void totalCopiesAreCappedAt10000() {
        long book = db.book(9_999);

        assertError(api.adjustStock(book, "ADD", 2, "Donation"), 409, "TOTAL_COPIES_LIMIT_EXCEEDED",
                TOTAL_COPIES_LIMIT_EXCEEDED_AZ);
        assertError(api.post("/api/books/" + book + "/stock-adjustments",
                        json("type", "ADD", "copies", 10_000, "reason", "Donation"), "en"),
                409, "TOTAL_COPIES_LIMIT_EXCEEDED", TOTAL_COPIES_LIMIT_EXCEEDED_EN);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 9_999, 9_999));
        assertThat(db.adjustments(book)).isEmpty();

        Response exact = api.adjustStock(book, "ADD", 1, "Donation");
        assertThat(exact.status()).as("%s", exact).isEqualTo(201);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 10_000, 10_000));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"type\":\"ADD\",\"copies\":0,\"reason\":\"r\"}",
            "{\"type\":\"ADD\",\"copies\":10001,\"reason\":\"r\"}",
            "{\"type\":\"ADD\",\"copies\":1,\"reason\":\"  \"}",
            "{\"type\":\"ADD\",\"copies\":1}",
            "{\"copies\":1,\"reason\":\"r\"}",
            "{\"type\":\"LOST\",\"copies\":1,\"reason\":\"r\"}",
            "{\"type\":\"ADD\",\"copies\":1,\"reason\":\"r\",\"totalCopiesAfter\":5}"})
    void invalidStockAdjustmentsAre400AndChangeNothing(String body) {
        long book = db.book(2);

        Response response = api.post("/api/books/" + book + "/stock-adjustments", body);

        assertThat(response.status()).as("%s", response).isEqualTo(400);
        assertThat(response.code()).isIn("VALIDATION_FAILED", "MALFORMED_REQUEST");
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 2, 2));
        assertThat(db.countRows("book_stock_adjustment")).isZero();
    }

    @Test
    void stockAdjustmentsOfAnUnknownBookAre404() {
        assertError(api.adjustStock(999_999, "ADD", 1, "r"), 404, "BOOK_NOT_FOUND", BOOK_NOT_FOUND_AZ);
        assertError(api.stockAdjustments(999_999), 404, "BOOK_NOT_FOUND", BOOK_NOT_FOUND_AZ);
        Response empty = api.stockAdjustments(db.book(1));
        assertThat(empty.status()).as("%s", empty).isEqualTo(200);
        assertThat(empty.json().path("totalElements").asLong()).isZero();
    }

    // ============================================================================================ delete

    @Test
    void bookWithoutHistoryIsDeleted() {
        long book = db.book("Typo", "A", ISBN_A, 2, 2, false);
        long author = db.authorNamed("A");

        Response deleted = api.deleteBook(book);

        assertThat(deleted.status()).as("%s", deleted).isEqualTo(204);
        assertThat(deleted.body()).isEmpty();
        assertThat(db.bookState(book)).isNull();
        // ON DELETE CASCADE removed the book's links; the author itself stays.
        assertThat(db.queryLong("SELECT count(*) FROM book_author WHERE book_id = ?", book)).isZero();
        assertThat(api.getAuthor(author).status()).isEqualTo(200);
        assertError(api.getBook(book), 404, "BOOK_NOT_FOUND", BOOK_NOT_FOUND_AZ);
        assertError(api.deleteBook(book), 404, "BOOK_NOT_FOUND", BOOK_NOT_FOUND_AZ);
        assertThat(api.post("/api/books", json("title", "Fixed", "authorIds", List.of(author), "isbn", ISBN_A, "totalCopies", 1))
                .status()).as("the ISBN is free again").isEqualTo(201);
    }

    @Test
    void bookWithLoanOrStockHistoryIsNotDeleted() {
        long withReturnedLoan = db.book(1);
        db.returnedLoan(withReturnedLoan, db.member());
        long withActiveLoan = db.book(1);
        db.activeLoan(withActiveLoan, db.member());
        long withAdjustment = db.book(2);
        db.stockAdjustment(withAdjustment, "WITHDRAW", 1, "Damaged");
        long archivedWithHistory = db.archivedBook(1);
        db.returnedLoan(archivedWithHistory, db.member());

        assertError(api.deleteBook(withReturnedLoan), 409, "BOOK_HAS_HISTORY", BOOK_HAS_HISTORY_AZ);
        assertError(api.delete("/api/books/" + withActiveLoan, "en"), 409, "BOOK_HAS_HISTORY", BOOK_HAS_HISTORY_EN);
        assertError(api.deleteBook(withAdjustment), 409, "BOOK_HAS_HISTORY", BOOK_HAS_HISTORY_AZ);
        assertError(api.deleteBook(archivedWithHistory), 409, "BOOK_HAS_HISTORY", BOOK_HAS_HISTORY_AZ);

        for (long book : List.of(withReturnedLoan, withActiveLoan, withAdjustment, archivedWithHistory)) {
            assertThat(db.bookState(book)).as("book %d still present", book).isNotNull();
        }
        assertThat(db.countLoans()).isEqualTo(3);
        assertThat(db.adjustments(withAdjustment)).hasSize(1);
    }

    @Test
    void memberWithoutHistoryIsDeletedAndTheEmailIsFreed() {
        long member = db.member("Typo", "typo@example.az", true);

        Response deleted = api.deleteMember(member);

        assertThat(deleted.status()).as("%s", deleted).isEqualTo(204);
        assertThat(db.memberState(member)).isNull();
        assertError(api.getMember(member), 404, "MEMBER_NOT_FOUND", MEMBER_NOT_FOUND_AZ);
        assertError(api.deleteMember(member), 404, "MEMBER_NOT_FOUND", MEMBER_NOT_FOUND_AZ);
        assertThat(api.createMember("Fixed", "typo@example.az").status()).isEqualTo(201);
    }

    @Test
    void memberWithLoanHistoryIsNotDeleted() {
        long returned = db.member();
        db.returnedLoan(db.book(1), returned);
        long borrowing = db.inactiveMember();
        db.activeLoan(db.book(1), borrowing);

        assertError(api.deleteMember(returned), 409, "MEMBER_HAS_HISTORY", MEMBER_HAS_HISTORY_AZ);
        assertError(api.deleteMember(borrowing), 409, "MEMBER_HAS_HISTORY", MEMBER_HAS_HISTORY_AZ);
        assertThat(db.memberState(returned)).isNotNull();
        assertThat(db.memberState(borrowing)).isNotNull();
        assertThat(db.countLoans()).isEqualTo(2);
    }

    // ============================================================================================ search

    @Test
    void bookSearchMatchesTitleAuthorAndIsbnAndFiltersByArchived() {
        long nino = db.book("Əli və Nino", "Qurban Səid", ISBN_A, 1, 1, false);
        long percent = db.book("Endirim 50% kitabı", "Müəllif", null, 1, 1, false);
        long fiveHundred = db.book("Endirim 500 kitabı", "Müəllif", null, 1, 1, false);
        long underscore = db.book("snake_case", "Proqramçı", null, 1, 1, false);
        long noUnderscore = db.book("snakeXcase", "Proqramçı", null, 1, 1, false);
        long archived = db.book("Köhnə Nino", "Arxiv", ISBN_B, 1, 1, true);

        assertThat(searchBooks("q=nino")).containsExactly(nino, archived);
        assertThat(searchBooks("q=NINO")).as("case-insensitive").containsExactly(nino, archived);
        assertThat(searchBooks("q=" + enc("qurban"))).as("author").containsExactly(nino);
        assertThat(searchBooks("q=" + enc("QURBAN səid"))).as("author, case-insensitive").containsExactly(nino);
        assertThat(searchBooks("q=" + enc(ISBN_A))).as("ISBN as stored, with hyphens").containsExactly(nino);
        // % and _ are not escaped, so they work as LIKE wildcards.
        assertThat(searchBooks("q=" + enc("50%"))).containsExactly(percent, fiveHundred);
        assertThat(searchBooks("q=" + enc("e_c"))).containsExactly(underscore, noUnderscore);

        assertThat(searchBooks("archived=true")).containsExactly(archived);
        assertThat(searchBooks("archived=false")).containsExactly(nino, percent, fiveHundred, underscore, noUnderscore);
        assertThat(searchBooks("q=nino&archived=false")).containsExactly(nino);
        assertThat(searchBooks("")).as("no filter lists everything")
                .containsExactly(nino, percent, fiveHundred, underscore, noUnderscore, archived);
        assertThat(searchBooks("q=" + enc("   "))).as("blank q is no filter").hasSize(6);
        assertThat(searchBooks("q=nothing-like-this")).isEmpty();

        Response paged = api.get("/api/books?archived=false&page=1&size=2");
        assertThat(paged.json().path("totalElements").asLong()).isEqualTo(5);
        assertThat(paged.json().path("totalPages").asInt()).isEqualTo(3);
        assertThat(ids(paged)).containsExactly(fiveHundred, underscore);
        // A huge page number is capped (PageResponse.MAX_PAGE): an empty page, never a server error.
        Response farAway = api.get("/api/books?page=50000000&size=100");
        assertThat(farAway.status()).as("%s", farAway).isEqualTo(200);
        assertThat(ids(farAway)).isEmpty();
    }

    @Test
    void memberSearchMatchesNameAndEmailAndFiltersByActive() {
        long aysel = db.member("Aysel Məmmədova", "aysel@example.az", true);
        long murad = db.member("Murad Əliyev", "murad_a@example.az", true);
        long muradx = db.member("Murad Xəlilov", "muradxa@example.az", true);
        long gone = db.member("Aysel Köhnə", "old.aysel@example.az", false);

        assertThat(searchMembers("q=AYSEL")).containsExactly(aysel, gone);
        assertThat(searchMembers("q=" + enc("murad_a@"))).as("_ is a LIKE wildcard").containsExactly(murad, muradx);
        assertThat(searchMembers("q=" + enc("OLD.AYSEL@"))).as("email").containsExactly(gone);
        assertThat(searchMembers("active=false")).containsExactly(gone);
        assertThat(searchMembers("active=true")).containsExactly(aysel, murad, muradx);
        assertThat(searchMembers("q=aysel&active=true")).containsExactly(aysel);
        assertThat(searchMembers("")).containsExactly(aysel, murad, muradx, gone);
    }

    @Test
    void searchParametersAreValidated() {
        assertThat(api.get("/api/books?q=" + "x".repeat(101)).status()).isEqualTo(400);
        assertThat(api.get("/api/members?q=" + "x".repeat(101)).status()).isEqualTo(400);
        assertThat(api.get("/api/books?archived=maybe").status()).isEqualTo(400);
        assertThat(api.get("/api/members?active=maybe").status()).isEqualTo(400);
    }

    // ============================================================================================ helpers

    private List<Long> searchBooks(String query) {
        return ids(api.get("/api/books?size=100" + (query.isEmpty() ? "" : "&" + query)));
    }

    private List<Long> searchMembers(String query) {
        return ids(api.get("/api/members?size=100" + (query.isEmpty() ? "" : "&" + query)));
    }

    private static List<Long> ids(Response page) {
        assertThat(page.status()).as("%s", page).isEqualTo(200);
        List<Long> ids = new ArrayList<>();
        for (JsonNode item : page.json().path("content")) {
            ids.add(item.path("id").asLong());
        }
        return ids;
    }

    private static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
