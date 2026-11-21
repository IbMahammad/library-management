package az.library.management.support;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Worker threads for concurrent HTTP requests. Results are collected with {@code Future.get(timeout)}, so any
 * exception or assertion error inside a worker, or a hung worker, fails the test.
 *
 * <p>No silent failures: {@link #close()} fails the test if any submitted task was never consumed through
 * {@link #result}/{@link #results}, or completed exceptionally. (When the test body already failed, that error stays
 * primary and this one is attached as suppressed by try-with-resources.)
 */
public final class Workers implements AutoCloseable {

    public static final Duration RESULT_TIMEOUT = Duration.ofSeconds(90);

    private final ExecutorService executor;
    private final List<Future<?>> submitted = Collections.synchronizedList(new ArrayList<>());
    private final Set<Future<?>> consumed = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));

    public Workers(int threads) {
        this.executor = Executors.newFixedThreadPool(threads, runnable -> {
            Thread thread = new Thread(runnable, "acceptance-worker");
            thread.setDaemon(true);
            return thread;
        });
    }

    public <T> Future<T> submit(Callable<T> task) {
        Future<T> future = executor.submit(task);
        submitted.add(future);
        return future;
    }

    /** Waits for every future and returns the results in submission order. */
    public <T> List<T> results(List<Future<T>> futures) {
        List<T> results = new ArrayList<>(futures.size());
        for (Future<T> future : futures) {
            results.add(result(future));
        }
        return results;
    }

    public <T> T result(Future<T> future) {
        consumed.add(future);
        try {
            return future.get(RESULT_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Error error) {
                throw error;
            }
            throw new AssertionError("worker failed: " + cause, cause);
        } catch (TimeoutException e) {
            throw new AssertionError("worker did not finish within " + RESULT_TIMEOUT, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted", e);
        }
    }

    static String describe(Future<?> future) {
        try {
            return String.valueOf(future.get(0, TimeUnit.MILLISECONDS));
        } catch (ExecutionException e) {
            return "failed with " + e.getCause();
        } catch (Exception e) {
            return "state unknown: " + e;
        }
    }

    @Override
    public void close() {
        executor.shutdownNow();
        try {
            executor.awaitTermination(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        List<String> problems = new ArrayList<>();
        synchronized (submitted) {
            for (int i = 0; i < submitted.size(); i++) {
                Future<?> future = submitted.get(i);
                if (!consumed.contains(future)) {
                    problems.add("task #" + i + " was never consumed (" + (future.isDone() ? describe(future) : "still running") + ")");
                } else if (future.state() == Future.State.FAILED) {
                    problems.add("task #" + i + " failed: " + future.exceptionNow());
                }
            }
        }
        if (!problems.isEmpty()) {
            AssertionError error = new AssertionError("Unchecked worker outcomes: " + problems);
            synchronized (submitted) {
                for (Future<?> future : submitted) {
                    if (future.state() == Future.State.FAILED) {
                        error.addSuppressed(future.exceptionNow());
                    }
                }
            }
            throw error;
        }
    }
}
