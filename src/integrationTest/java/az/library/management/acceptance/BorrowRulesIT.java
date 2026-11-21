package az.library.management.acceptance;

import az.library.management.support.AbstractAcceptanceIT;
import az.library.management.support.ApiClient.Response;
import az.library.management.support.Db.BookRow;
import az.library.management.support.Db.LoanRow;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Sequential business rules over real HTTP. Every write scenario asserts the HTTP outcome (status, code, exact message)
 * and the committed database state read on a separate connection; the invariant oracle runs after each test.
 */
class BorrowRulesIT extends AbstractAcceptanceIT {

    @Test
    void createdBookStartsWithAllCopiesAvailable() {
        Response created = api.createBook("Əli və Nino", 3);

        assertThat(created.status()).as("%s", created).isEqualTo(201);
        assertThat(created.header("Location")).endsWith("/api/v1/books/" + created.id());
        assertThat(created.json().path("totalCopies").asInt()).isEqualTo(3);
        assertThat(created.json().path("availableCopies").asInt()).isEqualTo(3);
        assertThat(created.json().path("title").asString()).isEqualTo("Əli və Nino");
        assertThat(db.bookRow(created.id())).isEqualTo(new BookRow(created.id(), 3, 3));

        Response fetched = api.getBook(created.id());
        assertThat(fetched.status()).isEqualTo(200);
        assertThat(fetched.json().path("availableCopies").asInt()).isEqualTo(3);
    }

    @Test
    void borrowCreatesActiveLoanAndTakesOneCopy() {
        long book = db.book(2);
        long member = db.member();

        Response borrowed = api.borrow(book, member);

        assertThat(borrowed.status()).as("%s", borrowed).isEqualTo(201);
        assertThat(borrowed.header("Location")).endsWith("/api/v1/loans/" + borrowed.id());
        assertThat(borrowed.json().path("status").asString()).isEqualTo("ACTIVE");
        assertThat(borrowed.json().path("bookId").asLong()).isEqualTo(book);
        assertThat(borrowed.json().path("memberId").asLong()).isEqualTo(member);
        assertThat(borrowed.json().path("returnDate").isNull()).isTrue();
        LoanRow row = db.loan(borrowed.id());
        assertThat(row.status()).isEqualTo("ACTIVE");
        assertThat(row.returnDate()).isNull();
        assertThat(row.activeSlot()).isEqualTo(1);
        assertThat(db.availableCopies(book)).isEqualTo(1);
        assertThat(api.getBook(book).json().path("availableCopies").asInt()).isEqualTo(1);
    }

    @Test
    void zeroAvailableCopiesIsRejectedWithExactStockMessageAndChangesNothing() {
        long book = db.book(1);
        long holder = db.member();
        db.activeLoan(book, holder, 1);
        long member = db.member();
        long loansBefore = db.countLoans();

        Response response = api.borrow(book, member);

        assertProblem(response, 409, "BOOK_UNAVAILABLE", BOOK_UNAVAILABLE_AZ);
        assertThat(db.countLoans()).as("no new loan").isEqualTo(loansBefore);
        assertThat(db.countActiveLoans(member)).isZero();
        assertThat(db.bookRow(book)).as("stock unchanged").isEqualTo(new BookRow(book, 1, 0));
    }

    @Test
    void returnedLoansDoNotCountTowardsTheLimitAndTheFourthActiveLoanIsRejected() {
        long member = db.member();
        long history = db.book(5);
        // several RETURNED loans (history) + two ACTIVE loans
        db.returnedLoan(history, member, 1);
        db.returnedLoan(history, member, 2);
        db.returnedLoan(history, member, 3);
        db.returnedLoan(history, member, 1);
        db.activeLoan(db.book(1), member, 1);
        db.activeLoan(db.book(1), member, 2);
        long third = db.book(1);
        long fourth = db.book(4);

        Response ok = api.borrow(third, member);
        assertThat(ok.status()).as("%s", ok).isEqualTo(201);
        assertThat(db.loan(ok.id()).activeSlot()).isEqualTo(3);
        assertThat(db.availableCopies(third)).isZero();

        long loansBefore = db.countLoans();
        Response limit = api.borrow(fourth, member);

        assertProblem(limit, 409, "LOAN_LIMIT_REACHED", LOAN_LIMIT_REACHED_AZ);
        assertThat(db.countActiveLoans(member)).isEqualTo(3);
        assertThat(db.countLoans()).isEqualTo(loansBefore);
        assertThat(db.bookRow(fourth)).as("stock of the available book unchanged").isEqualTo(new BookRow(fourth, 4, 4));
    }

    @Test
    void whenBothRulesFailTheStockErrorWins() {
        long member = db.member();
        db.activeLoan(db.book(1), member, 1);
        db.activeLoan(db.book(1), member, 2);
        db.activeLoan(db.book(1), member, 3);
        long empty = db.book(1);
        db.activeLoan(empty, db.member(), 1);
        long loansBefore = db.countLoans();

        Response response = api.borrow(empty, member);

        assertProblem(response, 409, "BOOK_UNAVAILABLE", BOOK_UNAVAILABLE_AZ);
        assertThat(db.countLoans()).isEqualTo(loansBefore);
        assertThat(db.bookRow(empty)).isEqualTo(new BookRow(empty, 1, 0));
    }

    @Test
    void returnFreesASlotSoAMemberAtTheLimitCanBorrowAgain() {
        long member = db.member();
        long first = db.book(1);
        long loan1 = db.activeLoan(first, member, 1);
        db.activeLoan(db.book(1), member, 2);
        db.activeLoan(db.book(1), member, 3);
        long next = db.book(1);

        assertProblem(api.borrow(next, member), 409, "LOAN_LIMIT_REACHED", LOAN_LIMIT_REACHED_AZ);
        assertThat(db.availableCopies(next)).isEqualTo(1);

        Response returned = api.returnLoan(loan1);
        assertThat(returned.status()).as("%s", returned).isEqualTo(200);
        assertThat(returned.json().path("status").asString()).isEqualTo("RETURNED");
        assertThat(returned.json().path("returnDate").isNull()).isFalse();
        assertThat(db.loan(loan1).status()).isEqualTo("RETURNED");
        assertThat(db.availableCopies(first)).isEqualTo(1);

        Response again = api.borrow(next, member);
        assertThat(again.status()).as("%s", again).isEqualTo(201);
        assertThat(db.loan(again.id()).activeSlot()).as("the freed slot is reused").isEqualTo(1);
        assertThat(db.countActiveLoans(member)).isEqualTo(3);
        assertThat(db.availableCopies(next)).isZero();
    }

    @Test
    void returnTwiceIsRejectedAndKeepsTheFirstReturn() {
        long book = db.book(1);
        long loan = db.activeLoan(book, db.member(), 1);
        LoanRow before = db.loan(loan);
        clock.setInstant(java.time.Instant.parse("2030-01-15T08:00:00Z")); // 12:00 in Baku

        Response first = api.returnLoan(loan);
        assertThat(first.status()).as("%s", first).isEqualTo(200);
        LoanRow afterFirst = db.loan(loan);
        // Only status and return date change; the loan's history (book, member, slot, borrow date) is kept.
        assertThat(afterFirst).isEqualTo(new LoanRow(loan, before.bookId(), before.memberId(), "RETURNED",
                before.activeSlot(), before.borrowDate(), java.time.LocalDate.of(2030, 1, 15)));

        Response second = api.returnLoan(loan);
        assertProblem(second, 409, "LOAN_ALREADY_RETURNED", LOAN_ALREADY_RETURNED_AZ);
        assertThat(db.loan(loan)).isEqualTo(afterFirst);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 1, 1));
    }

    /** The return date is server-owned: a client-supplied value in the (unused) request body has no effect. */
    @Test
    void returnIgnoresAClientSuppliedReturnDate() {
        long book = db.book(1);
        long loan = db.activeLoan(book, db.member(), 1);
        clock.setInstant(java.time.Instant.parse("2030-01-15T08:00:00Z"));

        Response response = api.post("/api/v1/loans/" + loan + "/return", "{\"returnDate\":\"2000-01-01\"}");

        assertThat(response.status()).as("%s", response).isEqualTo(200);
        assertThat(response.json().path("returnDate").asString()).isEqualTo("2030-01-15");
        assertThat(db.loan(loan).returnDate()).isEqualTo(java.time.LocalDate.of(2030, 1, 15));
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 1, 1));
    }

    @Test
    void borrowWithUnknownBookOrMemberIsNotFoundAndChangesNothing() {
        long book = db.book(2);
        long member = db.member();

        assertProblem(api.borrow(999_999, member), 404, "BOOK_NOT_FOUND", "Kitab tapılmadı");
        assertProblem(api.borrow(book, 999_999), 404, "MEMBER_NOT_FOUND", "Üzv tapılmadı");
        // member is checked first
        assertProblem(api.borrow(999_998, 999_999), 404, "MEMBER_NOT_FOUND", "Üzv tapılmadı");
        assertProblem(api.returnLoan(999_999), 404, "LOAN_NOT_FOUND", "Kitab götürmə qeydi tapılmadı");

        assertThat(db.countLoans()).isZero();
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 2, 2));
    }

    @Test
    void loansCanBeListedByMemberAndStatus() {
        long member = db.member();
        long other = db.member();
        long book = db.book(5);
        long active = db.activeLoan(book, member, 1);
        long returned = db.returnedLoan(book, member, 2);
        db.activeLoan(book, other, 1);

        Response all = api.get("/api/v1/loans?memberId=" + member);
        assertThat(all.status()).isEqualTo(200);
        assertThat(ids(all)).containsExactly(active, returned);
        assertThat(all.json().path("totalElements").asLong()).isEqualTo(2);

        assertThat(ids(api.get("/api/v1/loans?memberId=" + member + "&status=ACTIVE"))).containsExactly(active);
        assertThat(ids(api.get("/api/v1/loans?memberId=" + member + "&status=RETURNED"))).containsExactly(returned);
        assertThat(ids(api.get("/api/v1/loans?status=ACTIVE"))).hasSize(2);

        Response loan = api.getLoan(returned);
        assertThat(loan.status()).isEqualTo(200);
        assertThat(loan.json().path("status").asString()).isEqualTo("RETURNED");
        assertThat(loan.json().path("returnDate").asString()).isEqualTo("2026-01-08");
    }

    private static List<Long> ids(Response page) {
        assertThat(page.status()).as("%s", page).isEqualTo(200);
        return page.json().path("content").valueStream().map(n -> n.path("id").asLong()).toList();
    }
}
