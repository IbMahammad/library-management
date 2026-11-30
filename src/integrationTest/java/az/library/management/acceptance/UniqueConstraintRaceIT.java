package az.library.management.acceptance;

import az.library.management.support.AbstractAcceptanceIT;
import az.library.management.support.ApiClient.Response;
import az.library.management.support.Workers;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Two registrations with the same e-mail at the same moment: the service does not check for duplicates itself, so the
 * second INSERT hits the unique constraint uq_member_email, which GlobalExceptionHandler turns into a 409 (never a 500).
 */
class UniqueConstraintRaceIT extends AbstractAcceptanceIT {

    private static final String EMAIL_CONFLICT_AZ = "Bu e-poçt ünvanı ilə üzv artıq mövcuddur";

    @Test
    void twoThreadsRegisteringTheSameEmailYieldOne201AndOne409() throws Exception {
        CyclicBarrier start = new CyclicBarrier(2);
        List<Response> responses;
        try (Workers workers = new Workers(2)) {
            List<Future<Response>> futures = List.of(
                    workers.submit(() -> {
                        start.await(30, TimeUnit.SECONDS);
                        return api.createMember("Lower", "same@example.az");
                    }),
                    workers.submit(() -> {
                        start.await(30, TimeUnit.SECONDS);
                        return api.createMember("Upper", "SAME@EXAMPLE.AZ");
                    }));
            responses = workers.results(futures);
        }

        assertNoServerErrors(responses);
        assertThat(countStatus(responses, 201)).as("%s", responses).isEqualTo(1);
        responses.stream().filter(r -> r.status() != 201)
                .forEach(r -> assertError(r, 409, "MEMBER_EMAIL_ALREADY_EXISTS", EMAIL_CONFLICT_AZ));
        assertThat(db.countRows("member")).isEqualTo(1);
    }
}
