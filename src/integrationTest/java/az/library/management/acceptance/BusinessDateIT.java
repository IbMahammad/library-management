package az.library.management.acceptance;

import az.library.management.support.AbstractAcceptanceIT;
import az.library.management.support.ApiClient.Response;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Business dates are calendar days in Asia/Baku (UTC+4, no DST), computed from the injected clock. Fixed-clock tests
 * at the UTC 20:00 boundary, which is Baku midnight.
 */
class BusinessDateIT extends AbstractAcceptanceIT {

    private static final Instant LAST_SECOND_OF_MARCH_10_IN_BAKU = Instant.parse("2026-03-10T19:59:59Z");
    private static final Instant MIDNIGHT_MARCH_11_IN_BAKU = Instant.parse("2026-03-10T20:00:00Z");

    @Test
    void borrowDateFollowsTheBakuCalendarDay() {
        long book = db.book(5);

        clock.setInstant(LAST_SECOND_OF_MARCH_10_IN_BAKU);
        Response before = api.borrow(book, db.member());
        clock.setInstant(MIDNIGHT_MARCH_11_IN_BAKU);
        Response after = api.borrow(book, db.member());

        assertThat(before.status()).as("%s", before).isEqualTo(201);
        assertThat(before.json().path("borrowDate").asString()).isEqualTo("2026-03-10");
        assertThat(db.loan(before.id()).borrowDate()).isEqualTo(LocalDate.of(2026, 3, 10));
        assertThat(after.status()).as("%s", after).isEqualTo(201);
        assertThat(after.json().path("borrowDate").asString()).isEqualTo("2026-03-11");
        assertThat(db.loan(after.id()).borrowDate()).isEqualTo(LocalDate.of(2026, 3, 11));
    }

    @Test
    void returnDateFollowsTheBakuCalendarDay() {
        long book = db.book(2);
        long first = db.activeLoan(book, db.member());
        long second = db.activeLoan(book, db.member());

        clock.setInstant(LAST_SECOND_OF_MARCH_10_IN_BAKU);
        Response r1 = api.returnLoan(first);
        clock.setInstant(MIDNIGHT_MARCH_11_IN_BAKU);
        Response r2 = api.returnLoan(second);

        assertThat(r1.status()).as("%s", r1).isEqualTo(200);
        assertThat(r1.json().path("returnDate").asString()).isEqualTo("2026-03-10");
        assertThat(db.loan(first).returnDate()).isEqualTo(LocalDate.of(2026, 3, 10));
        assertThat(r2.status()).as("%s", r2).isEqualTo(200);
        assertThat(r2.json().path("returnDate").asString()).isEqualTo("2026-03-11");
        assertThat(db.loan(second).returnDate()).isEqualTo(LocalDate.of(2026, 3, 11));
    }

    /** T11: 2026-11-16T20:30Z is 00:30 on 17 November in Baku. */
    @Test
    void borrowAndReturnJustAfterBakuMidnightUseTheNextDay() {
        clock.setInstant(Instant.parse("2026-11-16T20:30:00Z"));
        long book = db.book(1);

        Response borrowed = api.borrow(book, db.member());
        Response returned = api.returnLoan(borrowed.id());

        assertThat(borrowed.json().path("borrowDate").asString()).isEqualTo("2026-11-17");
        assertThat(returned.json().path("returnDate").asString()).isEqualTo("2026-11-17");
        assertThat(db.loan(borrowed.id()).borrowDate()).isEqualTo(LocalDate.of(2026, 11, 17));
        assertThat(db.loan(borrowed.id()).returnDate()).isEqualTo(LocalDate.of(2026, 11, 17));
    }

    @Test
    void sameDayBorrowAndReturnAtTheLastSecondOfTheDay() {
        clock.setInstant(LAST_SECOND_OF_MARCH_10_IN_BAKU);
        long book = db.book(1);

        Response borrowed = api.borrow(book, db.member());
        Response returned = api.returnLoan(borrowed.id());

        assertThat(returned.status()).as("%s", returned).isEqualTo(200);
        assertThat(returned.json().path("borrowDate").asString()).isEqualTo("2026-03-10");
        assertThat(returned.json().path("returnDate").asString()).isEqualTo("2026-03-10");
        assertThat(db.availableCopies(book)).isEqualTo(1);
    }

    @Test
    void aLoanIsDueAfter14DaysAndOverdueFromTheDayAfter() {
        clock.setInstant(LAST_SECOND_OF_MARCH_10_IN_BAKU);
        long member = db.member();
        long book = db.book(2);
        Response borrowed = api.borrow(book, member);
        assertThat(borrowed.json().path("dueDate").asString()).isEqualTo("2026-03-24");
        assertThat(borrowed.json().path("overdue").asBoolean()).isFalse();
        long returnedLoan = api.borrow(book, member).id();
        api.returnLoan(returnedLoan);

        // 23:59:59 on the due date in Baku: not overdue yet.
        clock.setInstant(Instant.parse("2026-03-24T19:59:59Z"));
        assertThat(api.getLoan(borrowed.id()).json().path("overdue").asBoolean()).isFalse();
        assertThat(api.get("/api/v1/loans?overdue=true").json().path("totalElements").asLong()).isZero();

        // Midnight in Baku: overdue. A returned loan is never overdue.
        clock.setInstant(Instant.parse("2026-03-24T20:00:00Z"));
        assertThat(api.getLoan(borrowed.id()).json().path("overdue").asBoolean()).isTrue();
        assertThat(api.getLoan(returnedLoan).json().path("overdue").asBoolean()).isFalse();
        Response overdue = api.get("/api/v1/loans?overdue=true");
        assertThat(overdue.json().path("totalElements").asLong()).isEqualTo(1);
        assertThat(overdue.json().path("content").get(0).path("id").asLong()).isEqualTo(borrowed.id());
    }
}
