package az.library.management.support;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Proves the harness cannot swallow worker outcomes (no Spring, no database). */
class WorkersSelfTest {

    @Test
    void closeFailsWhenASubmittedTaskWasNeverConsumed() throws Exception {
        Workers workers = new Workers(1);
        CountDownLatch ran = new CountDownLatch(1);
        workers.submit(() -> {
            ran.countDown();
            return "ignored";
        });
        assertThat(ran.await(10, TimeUnit.SECONDS)).isTrue();

        assertThatThrownBy(workers::close).isInstanceOf(AssertionError.class).hasMessageContaining("never consumed");
    }

    @Test
    void closeFailsWhenATaskFailedEvenIfItsFailureWasNotInspected() throws Exception {
        Workers workers = new Workers(1);
        Future<Object> failing = workers.submit(() -> {
            throw new IllegalStateException("boom");
        });
        assertThatThrownBy(() -> workers.result(failing)).isInstanceOf(AssertionError.class).hasMessageContaining("boom");

        assertThatThrownBy(workers::close).isInstanceOf(AssertionError.class).hasMessageContaining("failed");
    }

    @Test
    void closeSucceedsWhenEveryTaskWasConsumedAndSucceeded() {
        Workers workers = new Workers(2);
        Future<Integer> a = workers.submit(() -> 1);
        Future<Integer> b = workers.submit(() -> 2);
        assertThat(workers.results(java.util.List.of(a, b))).containsExactly(1, 2);

        assertThatCode(workers::close).doesNotThrowAnyException();
    }
}
