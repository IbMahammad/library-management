package az.library.management.acceptance;

import az.library.management.support.AbstractAcceptanceIT;
import az.library.management.support.ApiClient.Response;
import az.library.management.support.Db.BookRow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.http.HttpRequest;

import static az.library.management.support.ApiClient.json;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * HTTP contract edge cases over real HTTP: validation, malformed bodies, type coercion, server-owned fields, unknown
 * and invalid ids, and localisation (az default, en on request, unsupported -> az). Write attempts also assert that
 * nothing was created or changed in the database.
 */
class ApiEdgeCasesIT extends AbstractAcceptanceIT {

    private static final String VALIDATION_FAILED_AZ = "Sorğunun məlumatları yoxlamadan keçmədi";
    private static final String MALFORMED_AZ =
            "Sorğunun gövdəsi oxuna bilmədi: JSON formatı səhvdir, naməlum sahə və ya yanlış tipli dəyər var";
    private static final String INVALID_PARAMETER_AZ = "Yol və ya sorğu parametri yanlışdır";
    private static final String UNKNOWN_FIELD_AZ = "Naməlum və ya server tərəfindən təyin olunan sahədir; sorğuda göndərilə bilməz";
    private static final String BOOKS = "/api/v1/books";
    private static final String MEMBERS = "/api/v1/members";
    private static final String LOANS = "/api/v1/loans";

    // ------------------------------------------------------------------------------------------ book validation

    @Test
    void blankTitleAndAuthorAreRejected() {
        Response response = api.post(BOOKS, json("title", "  ", "author", "", "totalCopies", 1));

        assertProblem(response, 400, "VALIDATION_FAILED", VALIDATION_FAILED_AZ);
        assertThat(response.fieldError("title")).isEqualTo("Boş ola bilməz");
        assertThat(response.fieldError("author")).isEqualTo("Boş ola bilməz");
        assertThat(response.json().path("type").asString()).isEqualTo("urn:library:error:VALIDATION_FAILED");
        assertThat(response.json().path("instance").asString()).isEqualTo(BOOKS);
        assertThat(response.header("Content-Language")).isEqualTo("az");
        assertThat(db.countRows("book")).isZero();
    }

    @Test
    void tooLongTitleIsRejected() {
        Response response = api.post(BOOKS, json("title", "x".repeat(256), "author", "A", "totalCopies", 1));

        assertProblem(response, 400, "VALIDATION_FAILED", VALIDATION_FAILED_AZ);
        assertThat(response.fieldError("title")).isEqualTo("Uzunluq 255 simvoldan çox ola bilməz");
        assertThat(db.countRows("book")).isZero();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, -100})
    void nonPositiveTotalCopiesIsRejected(int copies) {
        Response response = api.post(BOOKS, json("title", "T", "author", "A", "totalCopies", copies));

        assertProblem(response, 400, "VALIDATION_FAILED", VALIDATION_FAILED_AZ);
        assertThat(response.fieldError("totalCopies")).isEqualTo("Ən azı 1 olmalıdır");
        assertThat(db.countRows("book")).isZero();
    }

    @Test
    void missingTotalCopiesIsRejected() {
        Response response = api.post(BOOKS, json("title", "T", "author", "A"));

        assertProblem(response, 400, "VALIDATION_FAILED", VALIDATION_FAILED_AZ);
        assertThat(response.fieldError("totalCopies")).isEqualTo("Bu sahə mütləqdir");
        assertThat(db.countRows("book")).isZero();
    }

    @Test
    void validationMessagesAreEnglishOnRequest() {
        Response response = api.post(BOOKS, json("title", "", "author", "A", "totalCopies", 0), "en");

        assertProblem(response, 400, "VALIDATION_FAILED", "The request contains invalid fields");
        assertThat(response.fieldError("title")).isEqualTo("Must not be blank");
        assertThat(response.fieldError("totalCopies")).isEqualTo("Must be at least 1");
        assertThat(response.header("Content-Language")).isEqualTo("en");
    }

    // ------------------------------------------------------------------------------------------ malformed / types

    @Test
    void malformedJsonIsRejected() {
        Response response = api.post(BOOKS, "{\"title\": \"T\", \"author\": ");

        assertProblem(response, 400, "MALFORMED_REQUEST", MALFORMED_AZ);
        assertThat(db.countRows("book")).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"abc\"", "\"5\"", "1.9", "true", "[1]", "{}"})
    void wrongTypeForTotalCopiesIsRejectedWithoutCoercion(String value) {
        Response response = api.post(BOOKS, "{\"title\":\"T\",\"author\":\"A\",\"totalCopies\":" + value + "}");

        assertProblem(response, 400, "MALFORMED_REQUEST", MALFORMED_AZ);
        assertThat(response.fieldError("totalCopies")).isEqualTo("Dəyərin tipi və ya formatı yanlışdır");
        assertThat(db.countRows("book")).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"1\"", "1.9", "\"x\""})
    void wrongTypeForBorrowIdsIsRejectedWithoutCoercion(String value) {
        long book = db.book(1);
        long member = db.member();

        Response response = api.post(LOANS, "{\"bookId\":" + value + ",\"memberId\":" + member + "}");

        assertProblem(response, 400, "MALFORMED_REQUEST", MALFORMED_AZ);
        assertThat(db.countLoans()).isZero();
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 1, 1));
    }

    @Test
    void wrongContentTypeIsRejected() {
        Response response = api.send(api.request(BOOKS, null)
                .header("Content-Type", "text/plain")
                .POST(HttpRequest.BodyPublishers.ofString(json("title", "T", "author", "A", "totalCopies", 1))));

        assertProblem(response, 415, "UNSUPPORTED_MEDIA_TYPE", "Məzmun tipi dəstəklənmir; application/json istifadə edin");
        assertThat(db.countRows("book")).isZero();
    }

    // ------------------------------------------------------------------------------------------ server-owned fields

    @ParameterizedTest
    @ValueSource(strings = {"\"availableCopies\":5", "\"id\":7", "\"createdAt\":\"2026-01-01T00:00:00Z\"", "\"foo\":1"})
    void serverOwnedOrUnknownBookFieldsAreRejectedAndNothingIsCreated(String extra) {
        Response response = api.post(BOOKS, "{\"title\":\"T\",\"author\":\"A\",\"totalCopies\":5," + extra + "}");

        assertProblem(response, 400, "MALFORMED_REQUEST", MALFORMED_AZ);
        String field = extra.substring(1, extra.indexOf('"', 1));
        assertThat(response.fieldError(field)).isEqualTo(UNKNOWN_FIELD_AZ);
        assertThat(db.countRows("book")).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"id\":7", "\"createdAt\":\"2026-01-01T00:00:00Z\""})
    void serverOwnedMemberFieldsAreRejectedAndNothingIsCreated(String extra) {
        Response response = api.post(MEMBERS, "{\"fullName\":\"N\",\"email\":\"n@example.az\"," + extra + "}");

        assertProblem(response, 400, "MALFORMED_REQUEST", MALFORMED_AZ);
        assertThat(db.countRows("member")).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"returnDate\":\"2026-01-01\"", "\"status\":\"RETURNED\"", "\"borrowDate\":\"2026-01-01\"",
            "\"id\":1", "\"availableCopies\":0"})
    void serverOwnedLoanFieldsInTheBorrowBodyAreRejectedAndNothingChanges(String extra) {
        long book = db.book(2);
        long member = db.member();

        Response response = api.post(LOANS, "{\"bookId\":" + book + ",\"memberId\":" + member + "," + extra + "}");

        assertProblem(response, 400, "MALFORMED_REQUEST", MALFORMED_AZ);
        assertThat(db.countLoans()).isZero();
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 2, 2));
    }

    // ------------------------------------------------------------------------------------------ unsafe text

    private static final String TEXT_INVALID_AZ = "İcazə verilməyən simvollar var (idarəetmə simvolları və ya yanlış Unicode)";

    /** JSON escapes (written with a doubled backslash so javac does not translate them): NUL, lone surrogates, ESC. */
    @ParameterizedTest
    @ValueSource(strings = {"Kitab\\u0000X", "\\uD800", "Kitab \\uDC00 sonu", "Esc\\u001b[31m"})
    void unsafeCharactersInBookTitleAreRejectedAndNothingIsCreated(String jsonEscapedTitle) {
        Response response = api.post(BOOKS, "{\"title\":\"" + jsonEscapedTitle + "\",\"author\":\"A\",\"totalCopies\":1}");

        assertProblem(response, 400, "VALIDATION_FAILED", VALIDATION_FAILED_AZ);
        assertThat(response.fieldError("title")).isEqualTo(TEXT_INVALID_AZ);
        assertThat(db.countRows("book")).isZero();
    }

    @Test
    void nulInAuthorIsRejected() {
        Response response = api.post(BOOKS, "{\"title\":\"T\",\"author\":\"A\\u0000B\",\"totalCopies\":1}", "en");

        assertProblem(response, 400, "VALIDATION_FAILED", "The request contains invalid fields");
        assertThat(response.fieldError("author"))
                .isEqualTo("Contains characters that are not allowed (control characters or invalid Unicode)");
        assertThat(db.countRows("book")).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Ad\\u0000Soyad", "\\uD83D", "Ad\\u0007"})
    void unsafeCharactersInFullNameAreRejectedAndNothingIsCreated(String jsonEscapedName) {
        Response response = api.post(MEMBERS, "{\"fullName\":\"" + jsonEscapedName + "\",\"email\":\"safe@example.az\"}");

        assertProblem(response, 400, "VALIDATION_FAILED", VALIDATION_FAILED_AZ);
        assertThat(response.fieldError("fullName")).isEqualTo(TEXT_INVALID_AZ);
        assertThat(db.countRows("member")).isZero();
    }

    @Test
    void nonAsciiEmailIsRejected() {
        Response response = api.post(MEMBERS, json("fullName", "N", "email", "aysəl@example.az"));

        assertProblem(response, 400, "VALIDATION_FAILED", VALIDATION_FAILED_AZ);
        assertThat(response.fieldError("email")).isEqualTo("Düzgün e-poçt ünvanı olmalıdır (yalnız ASCII simvolları)");
        assertThat(db.countRows("member")).isZero();
    }

    /** A valid surrogate PAIR (an emoji, one code point) and Azerbaijani letters are fine and round-trip unchanged. */
    @Test
    void validSupplementaryCharactersAndAzerbaijaniLettersAreAccepted() {
        Response response = api.post(BOOKS, "{\"title\":\"Kitab \\uD83D\\uDCDA ğüşıöçə\",\"author\":\"Ə\",\"totalCopies\":1}");

        assertThat(response.status()).as("%s", response).isEqualTo(201);
        String expected = "Kitab " + new String(Character.toChars(0x1F4DA)) + " ğüşıöçə";
        assertThat(response.json().path("title").asString()).isEqualTo(expected);
        assertThat(db.queryStrings("SELECT title FROM book")).containsExactly(expected);
    }

    // ------------------------------------------------------------------------------------------ members

    @Test
    void invalidMemberFieldsAreRejected() {
        Response badEmail = api.post(MEMBERS, json("fullName", "N", "email", "not-an-email"));
        assertProblem(badEmail, 400, "VALIDATION_FAILED", VALIDATION_FAILED_AZ);
        assertThat(badEmail.fieldError("email")).isEqualTo("Düzgün e-poçt ünvanı olmalıdır (yalnız ASCII simvolları)");

        Response blank = api.post(MEMBERS, json("fullName", " ", "email", "a@example.az"));
        assertProblem(blank, 400, "VALIDATION_FAILED", VALIDATION_FAILED_AZ);
        assertThat(blank.fieldError("fullName")).isEqualTo("Boş ola bilməz");

        Response tooLong = api.post(MEMBERS, json("fullName", "y".repeat(256), "email", "b@example.az"));
        assertProblem(tooLong, 400, "VALIDATION_FAILED", VALIDATION_FAILED_AZ);
        assertThat(tooLong.fieldError("fullName")).isEqualTo("Uzunluq 255 simvoldan çox ola bilməz");

        assertThat(db.countRows("member")).isZero();
    }

    @Test
    void memberEmailIsStoredLowerCaseAndUniqueCaseInsensitively() {
        Response created = api.createMember("Aysel Məmmədova", "Aysel@Example.AZ");
        assertThat(created.status()).as("%s", created).isEqualTo(201);
        assertThat(created.json().path("email").asString()).isEqualTo("aysel@example.az");

        Response duplicate = api.createMember("Other", "AYSEL@example.az");
        assertProblem(duplicate, 409, "MEMBER_EMAIL_ALREADY_EXISTS", "Bu e-poçt ünvanı ilə üzv artıq mövcuddur");
        assertThat(db.countRows("member")).isEqualTo(1);
    }

    @Test
    void duplicateIsbnIsAConflict() {
        assertThat(api.post(BOOKS, json("title", "T", "author", "A", "isbn", "978-9952-34-123-4", "totalCopies", 1))
                .status()).isEqualTo(201);

        Response duplicate = api.post(BOOKS, json("title", "T2", "author", "A2", "isbn", "978-9952-34-123-4", "totalCopies", 2));

        assertProblem(duplicate, 409, "BOOK_ISBN_ALREADY_EXISTS", "Bu ISBN ilə kitab artıq mövcuddur");
        assertThat(db.countRows("book")).isEqualTo(1);
    }

    @Test
    void borrowBodyWithMissingIdsIsRejected() {
        Response response = api.post(LOANS, "{}");

        assertProblem(response, 400, "VALIDATION_FAILED", VALIDATION_FAILED_AZ);
        assertThat(response.fieldError("bookId")).isEqualTo("Bu sahə mütləqdir");
        assertThat(response.fieldError("memberId")).isEqualTo("Bu sahə mütləqdir");
        assertThat(db.countLoans()).isZero();
    }

    // ------------------------------------------------------------------------------------------ ids

    @Test
    void unknownIdsAreNotFoundWithExactCodes() {
        assertProblem(api.get(BOOKS + "/999999"), 404, "BOOK_NOT_FOUND", "Kitab tapılmadı");
        assertProblem(api.get(MEMBERS + "/999999"), 404, "MEMBER_NOT_FOUND", "Üzv tapılmadı");
        assertProblem(api.get(LOANS + "/999999"), 404, "LOAN_NOT_FOUND", "Kitab götürmə qeydi tapılmadı");
        assertProblem(api.returnLoan(999_999), 404, "LOAN_NOT_FOUND", "Kitab götürmə qeydi tapılmadı");
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "-1", "0", "1.5", "99999999999999999999"})
    void invalidPathIdsAreBadRequests(String id) {
        assertProblem(api.get(BOOKS + "/" + id), 400, "INVALID_PARAMETER", INVALID_PARAMETER_AZ);
        assertProblem(api.get(MEMBERS + "/" + id), 400, "INVALID_PARAMETER", INVALID_PARAMETER_AZ);
        assertProblem(api.get(LOANS + "/" + id), 400, "INVALID_PARAMETER", INVALID_PARAMETER_AZ);
        Response returned = api.send(api.request(LOANS + "/" + id + "/return", null)
                .POST(HttpRequest.BodyPublishers.noBody()));
        assertProblem(returned, 400, "INVALID_PARAMETER", INVALID_PARAMETER_AZ);
        assertThat(returned.fieldError("id")).isEqualTo("Müsbət tam ədəd olmalıdır");
    }

    @Test
    void invalidListQueryParametersAreBadRequests() {
        assertProblem(api.get(LOANS + "?status=LOST"), 400, "INVALID_PARAMETER", INVALID_PARAMETER_AZ);
        assertProblem(api.get(LOANS + "?memberId=-1"), 400, "INVALID_PARAMETER", INVALID_PARAMETER_AZ);
        assertProblem(api.get(LOANS + "?memberId=x"), 400, "INVALID_PARAMETER", INVALID_PARAMETER_AZ);
        assertProblem(api.get(BOOKS + "?size=0"), 400, "INVALID_PARAMETER", INVALID_PARAMETER_AZ);
        assertProblem(api.get(BOOKS + "?size=101"), 400, "INVALID_PARAMETER", INVALID_PARAMETER_AZ);
        assertProblem(api.get(BOOKS + "?page=-1"), 400, "INVALID_PARAMETER", INVALID_PARAMETER_AZ);
    }

    // ------------------------------------------------------------------------------------------ languages

    @Test
    void lendingConflictsAreLocalised() {
        long empty = db.book(1);
        db.activeLoan(empty, db.member(), 1);
        long member = db.member();
        String body = json("bookId", empty, "memberId", member);

        Response az = api.post(LOANS, body);
        Response en = api.post(LOANS, body, "en");
        Response enUs = api.post(LOANS, body, "en-US,en;q=0.9");
        Response unsupported = api.post(LOANS, body, "fr");
        Response explicitAz = api.post(LOANS, body, "az");

        assertProblem(az, 409, "BOOK_UNAVAILABLE", BOOK_UNAVAILABLE_AZ);
        assertThat(az.header("Content-Language")).isEqualTo("az");
        assertProblem(en, 409, "BOOK_UNAVAILABLE", BOOK_UNAVAILABLE_EN);
        assertThat(en.header("Content-Language")).isEqualTo("en");
        assertProblem(enUs, 409, "BOOK_UNAVAILABLE", BOOK_UNAVAILABLE_EN);
        assertProblem(unsupported, 409, "BOOK_UNAVAILABLE", BOOK_UNAVAILABLE_AZ);
        assertThat(unsupported.header("Content-Language")).isEqualTo("az");
        assertProblem(explicitAz, 409, "BOOK_UNAVAILABLE", BOOK_UNAVAILABLE_AZ);

        long atLimit = db.member();
        db.activeLoan(db.book(1), atLimit, 1);
        db.activeLoan(db.book(1), atLimit, 2);
        db.activeLoan(db.book(1), atLimit, 3);
        long available = db.book(1);
        assertProblem(api.post(LOANS, json("bookId", available, "memberId", atLimit)), 409,
                "LOAN_LIMIT_REACHED", LOAN_LIMIT_REACHED_AZ);
        assertProblem(api.post(LOANS, json("bookId", available, "memberId", atLimit), "en"), 409,
                "LOAN_LIMIT_REACHED", LOAN_LIMIT_REACHED_EN);
        assertThat(db.availableCopies(available)).isEqualTo(1);
    }

    @Test
    void notFoundIsLocalised() {
        assertProblem(api.get(BOOKS + "/424242", "en"), 404, "BOOK_NOT_FOUND", "Book not found");
        assertProblem(api.get(MEMBERS + "/424242", "en"), 404, "MEMBER_NOT_FOUND", "Member not found");
        assertProblem(api.get(LOANS + "/424242", "en"), 404, "LOAN_NOT_FOUND", "Loan not found");
        assertProblem(api.get(BOOKS + "/424242", "de-DE"), 404, "BOOK_NOT_FOUND", "Kitab tapılmadı");
    }

    @Test
    void unknownPathIsAProblemDocument() {
        assertProblem(api.get("/api/v1/nothing-here"), 404, "RESOURCE_NOT_FOUND", "Sorğulanan resurs tapılmadı");
    }
}
