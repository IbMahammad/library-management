package az.library.management.acceptance;

import az.library.management.support.AbstractAcceptanceIT;
import az.library.management.support.ApiClient;
import az.library.management.support.ApiClient.Response;
import az.library.management.support.AppInstance;
import az.library.management.support.TestTokens;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import static az.library.management.support.ApiClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** End-to-end security over real HTTP: login, token checks, role rules and member ownership. */
class SecurityIT extends AbstractAcceptanceIT {

    private static final String PASSWORD = "Secret123!";
    // Strength 4 keeps fixtures fast; BCrypt hashes of any strength verify with the application's encoder.
    private static final String HASH = new BCryptPasswordEncoder(4).encode(PASSWORD);
    private static final String LOAN_NOT_FOUND_AZ = "Kitab götürmə qeydi tapılmadı";

    private Response login(String username, String password) {
        return api.anonymous().post("/api/auth/login", json("username", username, "password", password));
    }

    @Test
    void loginReturnsATokenThatWorksForTheUsersRole() {
        long member = db.member();
        db.appUser("aysel", HASH, "MEMBER", member, true);

        Response response = login("AYSEL", PASSWORD);

        assertThat(response.status()).as("%s", response).isEqualTo(200);
        assertThat(response.text("tokenType")).isEqualTo("Bearer");
        assertThat(response.json().path("expiresIn").asLong()).isEqualTo(3600);
        ApiClient asAysel = api.withToken(response.text("accessToken"));
        assertThat(asAysel.get("/api/members/me").json().path("id").asLong()).isEqualTo(member);
        assertError(asAysel.get("/api/members"), 403, "FORBIDDEN", "Bu əməliyyat üçün icazəniz yoxdur");
    }

    @Test
    void wrongPasswordAndUnknownUserGiveTheSameAnswer() {
        db.appUser("librarian2", HASH, "LIBRARIAN", null, true);
        db.appUser("disabled", HASH, "LIBRARIAN", null, false);

        Response wrongPassword = login("librarian2", "wrong");
        Response unknownUser = login("nobody", PASSWORD);
        Response disabled = login("disabled", PASSWORD);

        for (Response response : new Response[]{wrongPassword, unknownUser, disabled}) {
            assertError(response, 401, "UNAUTHORIZED", wrongPassword.message());
        }
    }

    @Test
    void fiveFailedLoginsBlockTheSixthAttemptWith429() {
        db.appUser("guessed", HASH, "LIBRARIAN", null, true);
        for (int i = 0; i < 5; i++) {
            assertThat(login("guessed", "wrong-" + i).status()).isEqualTo(401);
        }

        assertError(login("guessed", PASSWORD), 429, "TOO_MANY_ATTEMPTS", null);
    }

    @Test
    void missingInvalidOrExpiredTokensAre401() {
        assertError(api.anonymous().get("/api/books"), 401, "UNAUTHORIZED", null);
        assertError(api.withToken("not-a-jwt").get("/api/books"), 401, "UNAUTHORIZED", null);
        assertError(api.withToken(TestTokens.expiredLibrarian()).get("/api/books"), 401, "UNAUTHORIZED", null);
        // Public endpoints need no token.
        assertThat(api.anonymous().get("/actuator/health").status()).isEqualTo(200);
        assertThat(api.anonymous().get("/v3/api-docs").status()).isEqualTo(200);
    }

    @Test
    void anotherMembersLoanLooksExactlyLikeALoanThatDoesNotExist() {
        long book = db.book(2);
        long aysel = db.member();
        long othersLoan = db.activeLoan(book, db.member());
        long missingLoan = othersLoan + 1000;
        ApiClient asAysel = api.asMember(aysel);

        for (String language : new String[]{null, "en"}) {
            Response others = asAysel.get("/api/loans/" + othersLoan, language);
            Response missing = asAysel.get("/api/loans/" + missingLoan, language);
            assertThat(others.status()).as("%s / %s", others, missing).isEqualTo(missing.status()).isEqualTo(404);
            assertThat(others.code()).isEqualTo(missing.code()).isEqualTo("LOAN_NOT_FOUND");
            assertThat(others.json().path("status").asInt()).isEqualTo(missing.json().path("status").asInt());
            assertThat(others.message()).isEqualTo(missing.message());
        }
        Response othersReturn = asAysel.returnLoan(othersLoan);
        Response missingReturn = asAysel.returnLoan(missingLoan);
        assertThat(othersReturn.status()).isEqualTo(missingReturn.status()).isEqualTo(404);
        assertThat(othersReturn.code()).isEqualTo(missingReturn.code());
        assertThat(othersReturn.message()).isEqualTo(missingReturn.message());
        assertThat(db.availableCopies(book)).as("the other member's loan was not returned").isEqualTo(1);
    }

    @Test
    void aMemberBorrowsReturnsAndListsOnlyForThemselves() {
        long book = db.book(2);
        long aysel = db.member();
        long other = db.member();
        long othersLoan = db.activeLoan(book, other);
        ApiClient asAysel = api.asMember(aysel);

        assertError(asAysel.borrow(book, other), 403, "FORBIDDEN", null);
        // Another member's loan is 404, not 403: a member must not learn that it exists.
        assertError(asAysel.returnLoan(othersLoan), 404, "LOAN_NOT_FOUND", LOAN_NOT_FOUND_AZ);
        assertError(asAysel.getLoan(othersLoan), 404, "LOAN_NOT_FOUND", LOAN_NOT_FOUND_AZ);
        assertError(asAysel.get("/api/loans?memberId=" + other), 403, "FORBIDDEN", null);
        assertThat(db.availableCopies(book)).as("nothing changed").isEqualTo(1);

        Response own = asAysel.borrow(book, aysel);
        assertThat(own.status()).as("%s", own).isEqualTo(201);
        Response list = asAysel.get("/api/loans");
        assertThat(list.json().path("totalElements").asLong()).as("only the member's own loans").isEqualTo(1);
        assertThat(asAysel.returnLoan(own.id()).status()).isEqualTo(200);
    }

    @Test
    void aMemberSeesOnlyBooksThatAreNotArchivedAndCannotChangeThem() {
        long visible = db.book(1);
        long archived = db.archivedBook(1);
        ApiClient asMember = api.asMember(db.member());

        assertThat(asMember.getBook(visible).status()).isEqualTo(200);
        assertError(asMember.getBook(archived), 404, "BOOK_NOT_FOUND", null);
        // The archived filter is ignored for members: they always get only the books that can be borrowed.
        Response list = asMember.get("/api/books?archived=true");
        assertThat(list.json().path("totalElements").asLong()).isEqualTo(1);
        assertThat(list.json().path("content").get(0).path("id").asLong()).isEqualTo(visible);
        assertError(asMember.archiveBook(visible), 403, "FORBIDDEN", null);
        assertError(asMember.createBook("T", 1, db.author("A")), 403, "FORBIDDEN", null);
        assertError(asMember.adjustStock(visible, "ADD", 1, "x"), 403, "FORBIDDEN", null);
    }

    @Test
    void theApplicationDoesNotStartWithAShortJwtSecret() {
        assertThatThrownBy(() -> AppInstance.start("--library.security.jwt-secret=too-short").close())
                .hasStackTraceContaining("JWT_SECRET");
    }
}
