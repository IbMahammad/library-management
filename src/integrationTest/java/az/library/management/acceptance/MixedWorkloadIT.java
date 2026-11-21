package az.library.management.acceptance;

import az.library.management.support.AbstractAcceptanceIT;
import az.library.management.support.ApiClient.Response;
import az.library.management.support.Workers;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Many concurrent random borrows and returns over a few books and members. The schedule is generated up front from a
 * fixed seed (reproducible operation mix; thread interleaving is of course not). Afterwards the invariant oracle must
 * hold, there must be no 5xx, and the database must agree with the responses: loans = 201s, RETURNED = 200s.
 */
class MixedWorkloadIT extends AbstractAcceptanceIT {

    private static final long SEED = 20261116L;
    private static final int THREADS = 8;
    private static final int OPERATIONS = 400;

    private record Op(boolean borrow, int book, int member, int loanPick) {
    }

    @Test
    void randomConcurrentBorrowsAndReturnsKeepEveryInvariant() throws Exception {
        List<Long> books = List.of(db.book(1), db.book(2), db.book(2), db.book(3));
        List<Long> members = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            members.add(db.member());
        }
        Random random = new Random(SEED);
        List<Op> schedule = new ArrayList<>();
        for (int i = 0; i < OPERATIONS; i++) {
            schedule.add(new Op(random.nextInt(100) < 60, random.nextInt(books.size()), random.nextInt(members.size()),
                    random.nextInt(1_000_000)));
        }
        List<Long> createdLoans = new CopyOnWriteArrayList<>();
        List<Response> responses = new CopyOnWriteArrayList<>();
        CyclicBarrier start = new CyclicBarrier(THREADS);

        try (Workers workers = new Workers(THREADS)) {
            List<Future<Void>> futures = new ArrayList<>();
            for (int t = 0; t < THREADS; t++) {
                int thread = t;
                futures.add(workers.submit(() -> {
                    start.await(30, TimeUnit.SECONDS);
                    for (int i = thread; i < schedule.size(); i += THREADS) {
                        Op op = schedule.get(i);
                        Response response;
                        if (!op.borrow() && !createdLoans.isEmpty()) {
                            response = api.returnLoan(createdLoans.get(op.loanPick() % createdLoans.size()));
                        } else {
                            response = api.borrow(books.get(op.book()), members.get(op.member()));
                            if (response.status() == 201) {
                                createdLoans.add(response.id());
                            }
                        }
                        responses.add(response);
                    }
                    return null;
                }));
            }
            workers.results(futures);
        }

        assertNoServerErrors(responses);
        Map<Integer, Long> byStatus = responses.stream().collect(Collectors.groupingBy(Response::status, Collectors.counting()));
        assertThat(byStatus.keySet()).as("only 200/201/409: %s", byStatus).isSubsetOf(Set.of(200, 201, 409));
        assertThat(responses.stream().filter(r -> r.status() == 409).map(Response::code).collect(Collectors.toSet()))
                .isSubsetOf(Set.of("BOOK_UNAVAILABLE", "LOAN_LIMIT_REACHED", "LOAN_ALREADY_RETURNED"));
        assertThat(byStatus.getOrDefault(201, 0L)).as("the workload actually borrowed: %s", byStatus).isPositive();
        assertThat(byStatus.getOrDefault(200, 0L)).as("the workload actually returned: %s", byStatus).isPositive();

        db.assertInvariants();
        assertThat(db.countLoans()).as("one loan row per 201").isEqualTo(byStatus.getOrDefault(201, 0L));
        assertThat(db.queryLong("SELECT count(*) FROM loan WHERE status = 'RETURNED'"))
                .as("one RETURNED row per 200").isEqualTo(byStatus.getOrDefault(200, 0L));
    }
}
