package az.library.management.acceptance;

import az.library.management.support.AbstractAcceptanceIT;
import az.library.management.support.ApiClient;
import az.library.management.support.ApiClient.Response;
import az.library.management.support.AppInstance;
import az.library.management.support.Db.BookRow;
import az.library.management.support.LockBlocker;
import az.library.management.support.Workers;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T8: two application instances (two Spring contexts, two Hikari pools, two Tomcat ports) on the same database.
 * Workers are split across both instances, so any JVM-local coordination would be exposed.
 */
class MultiInstanceIT extends AbstractAcceptanceIT {

    private static AppInstance second;

    @BeforeAll
    static void startSecondInstance() {
        second = AppInstance.start();
    }

    @AfterAll
    static void stopSecondInstance() {
        if (second != null) {
            second.close();
        }
    }

    private ApiClient instance(int i) {
        return i % 2 == 0 ? api : second.api();
    }

    @Test
    void secondInstanceIsADistinctServerOnTheSameDatabase() {
        assertThat(second.api().baseUrl()).isNotEqualTo(api.baseUrl());
        long book = createBookOverHttp("Created on instance one", 2);
        Response seen = second.api().getBook(book);
        assertThat(seen.status()).isEqualTo(200);
        assertThat(seen.json().path("availableCopies").asInt()).isEqualTo(2);
    }

    @Test
    void lastCopyRaceAcrossTwoInstances() throws Exception {
        int n = 8;
        long book = db.book(1);
        List<Long> members = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            members.add(db.member());
        }

        List<Response> responses;
        try (LockBlocker blocker = new LockBlocker(DATABASE).lockBook(book); Workers workers = new Workers(n)) {
            List<Future<Response>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                ApiClient client = instance(i);
                long member = members.get(i);
                futures.add(workers.submit(() -> client.borrow(book, member)));
            }
            blocker.awaitWaiters(n, futures);
            blocker.rollback();
            responses = workers.results(futures);
        }

        assertNoServerErrors(responses);
        assertThat(countStatus(responses, 201)).as("%s", responses).isEqualTo(1);
        responses.stream().filter(r -> r.status() != 201)
                .forEach(r -> assertProblem(r, 409, "BOOK_UNAVAILABLE", BOOK_UNAVAILABLE_AZ));
        assertThat(db.loans()).hasSize(1);
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 1, 0));
    }

    @Test
    void memberLimitRaceAcrossTwoInstances() throws Exception {
        int n = 6;
        long member = db.member();
        db.activeLoan(db.book(1), member, 1);
        db.activeLoan(db.book(1), member, 2);
        List<Long> books = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            books.add(db.book(1));
        }

        List<Response> responses;
        try (LockBlocker blocker = new LockBlocker(DATABASE).lockMember(member); Workers workers = new Workers(n)) {
            List<Future<Response>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                ApiClient client = instance(i);
                long book = books.get(i);
                futures.add(workers.submit(() -> client.borrow(book, member)));
            }
            blocker.awaitWaiters(n, futures);
            blocker.rollback();
            responses = workers.results(futures);
        }

        assertNoServerErrors(responses);
        assertThat(countStatus(responses, 201)).as("%s", responses).isEqualTo(1);
        responses.stream().filter(r -> r.status() != 201)
                .forEach(r -> assertProblem(r, 409, "LOAN_LIMIT_REACHED", LOAN_LIMIT_REACHED_AZ));
        assertThat(db.countActiveLoans(member)).isEqualTo(3);
        assertThat(books.stream().mapToInt(db::availableCopies).sum()).isEqualTo(n - 1);
    }

    @Test
    void doubleReturnAcrossTwoInstances() throws Exception {
        long book = db.book(1);
        long loan = db.activeLoan(book, db.member(), 1);

        List<Response> responses;
        try (LockBlocker blocker = new LockBlocker(DATABASE).lockLoan(loan); Workers workers = new Workers(2)) {
            List<Future<Response>> futures = List.of(
                    workers.submit(() -> api.returnLoan(loan)),
                    workers.submit(() -> second.api().returnLoan(loan)));
            blocker.awaitWaiters(2, futures);
            blocker.rollback();
            responses = workers.results(futures);
        }

        assertThat(countStatus(responses, 200)).as("%s", responses).isEqualTo(1);
        responses.stream().filter(r -> r.status() != 200)
                .forEach(r -> assertProblem(r, 409, "LOAN_ALREADY_RETURNED", LOAN_ALREADY_RETURNED_AZ));
        assertThat(db.bookRow(book)).isEqualTo(new BookRow(book, 1, 1));
    }
}
