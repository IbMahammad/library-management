package az.library.management.performance;

import az.library.management.performance.PerfSupport.Resp;
import com.zaxxer.hikari.HikariPoolMXBean;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.context.ConfigurableApplicationContext;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static az.library.management.performance.PerfSupport.borrowJson;
import static az.library.management.performance.PerfSupport.call;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Deliverable 2: lock contention with PRODUCTION pool/timeouts (pool 10, connection-timeout 5s, lock_timeout 5s).
 * Real HTTP (Tomcat threads), embedded native PostgreSQL 18 on the same machine. Lock waits are sampled from a raw
 * connection outside the pool (pg_locks NOT granted, pg_stat_activity wait_event_type = 'Lock'), pool waiters from
 * the Hikari MXBean. Timings are printed, not asserted. Output: {@code build/perf/lock-contention.txt}.
 */
@EnabledIfEnvironmentVariable(named = "LIBRARY_PERF", matches = "1", disabledReason = "opt-in: LIBRARY_PERF=1 (slow, timing-based)")
class LockContentionPerfIT {

    private static final String OUT = "lock-contention.txt";
    private static final AtomicInteger TAG = new AtomicInteger();

    private static EmbeddedPostgres pg;
    private static ConfigurableApplicationContext app;
    private static int port;
    private static HikariPoolMXBean pool;
    private static Connection admin;

    @BeforeAll
    static void start() throws Exception {
        pg = PerfSupport.startPostgres(null);
        app = PerfSupport.startApp(pg);
        port = PerfSupport.port(app);
        pool = PerfSupport.pool(app);
        admin = PerfSupport.rawConnection(pg, "perfadmin");
        PerfSupport.reset(OUT);
        PerfSupport.write(OUT, "cores=" + Runtime.getRuntime().availableProcessors() + " os=" + System.getProperty("os.name")
                + " java=" + System.getProperty("java.version") + " pg=" + PerfSupport.queryLines(admin, "SHOW server_version"));
    }

    @AfterAll
    static void stop() throws Exception {
        if (admin != null) {
            admin.close();
        }
        if (app != null) {
            app.close();
        }
        if (pg != null) {
            pg.close();
        }
    }

    // ------------------------------------------------------------------------------------------------- seeding

    private static List<Long> members(int n) throws SQLException {
        int tag = TAG.incrementAndGet();
        return ids("INSERT INTO member (full_name, email, created_at) SELECT 'P' || g, 'p" + tag + "-' || g || '@x.io', now()"
                + " FROM generate_series(1, " + n + ") g RETURNING id");
    }

    private static List<Long> books(int n, int copies) throws SQLException {
        return ids("INSERT INTO book (title, author, total_copies, available_copies, created_at) SELECT 'B' || g, 'A', "
                + copies + ", " + copies + ", now() FROM generate_series(1, " + n + ") g RETURNING id");
    }

    private static List<Long> ids(String sql) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (Statement s = admin.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            while (rs.next()) {
                ids.add(rs.getLong(1));
            }
        }
        return ids;
    }

    // ------------------------------------------------------------------------------------------------- sampler

    /** Polls lock waiters and pool waiters every ~2 ms on its own raw connection. */
    static final class Sampler implements AutoCloseable {
        final AtomicBoolean running = new AtomicBoolean(true);
        final Thread thread;
        volatile int samples, samplesWithLockWait, maxLockWaiters, maxPoolWaiters, maxActive;
        volatile long sumLockWaiters;
        final Map<String, Integer> lockTypes = new ConcurrentHashMap<>();

        final Connection conn;
        volatile Exception failure;

        Sampler() throws Exception {
            conn = PerfSupport.rawConnection(pg, "perfsampler");
            sampleOnce(conn.createStatement());
            thread = new Thread(this::loop, "lock-sampler");
            thread.setDaemon(true);
            thread.start();
        }

        private void loop() {
            try (Connection c = conn; Statement s = c.createStatement()) {
                while (running.get()) {
                    sampleOnce(s);
                    Thread.sleep(2);
                }
            } catch (Exception e) {
                failure = e;
            }
        }

        private void sampleOnce(Statement s) throws SQLException {
            int waiters;
            try (ResultSet rs = s.executeQuery("SELECT locktype, count(*) FROM pg_locks WHERE NOT granted GROUP BY 1")) {
                while (rs.next()) {
                    lockTypes.merge(rs.getString(1), rs.getInt(2), Math::max);
                }
            }
            try (ResultSet rs = s.executeQuery("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'"
                    + " AND application_name = 'app'")) {
                rs.next();
                waiters = rs.getInt(1);
            }
            samples++;
            if (waiters > 0) {
                samplesWithLockWait++;
            }
            sumLockWaiters += waiters;
            maxLockWaiters = Math.max(maxLockWaiters, waiters);
            maxPoolWaiters = Math.max(maxPoolWaiters, pool.getThreadsAwaitingConnection());
            maxActive = Math.max(maxActive, pool.getActiveConnections());
        }

        String summary() {
            if (failure != null) {
                return "SAMPLER FAILED: " + failure;
            }
            if (samples < 5) {
                return "lockWait=NOT SAMPLED (" + samples + " samples)";
            }
            return String.format("lockWaitSamples=%d/%d (%.0f%%) maxLockWaiters=%d avgLockWaiters=%.2f maxPoolWaiters=%d maxActive=%d types=%s",
                    samplesWithLockWait, samples, samples == 0 ? 0 : 100.0 * samplesWithLockWait / samples, maxLockWaiters,
                    samples == 0 ? 0 : (double) sumLockWaiters / samples, maxPoolWaiters, maxActive, lockTypes);
        }

        @Override
        public void close() throws InterruptedException {
            running.set(false);
            thread.join(2000);
        }
    }

    // ------------------------------------------------------------------------------------------------ load

    record Run(double wallMs, double rps, double p50, double p95, double max, Map<Integer, Integer> statuses, String locks) {
        String line() {
            return String.format("wall=%7.1fms rps=%7.1f p50=%6.1fms p95=%6.1fms max=%7.1fms statuses=%s %s",
                    wallMs, rps, p50, p95, max, statuses, locks);
        }
    }

    /** Fires all borrow bodies with {@code concurrency} client threads, released together. */
    private static Run load(List<String> bodies, int concurrency) throws Exception {
        ExecutorService exec = Executors.newFixedThreadPool(concurrency);
        List<Double> lat = Collections.synchronizedList(new ArrayList<>());
        Map<Integer, Integer> statuses = new TreeMap<>();
        AtomicInteger next = new AtomicInteger();
        CountDownLatch go = new CountDownLatch(1);
        List<Future<?>> fs = new ArrayList<>();
        try (Sampler sampler = new Sampler()) {
            for (int t = 0; t < concurrency; t++) {
                fs.add(exec.submit(() -> {
                    go.await();
                    int i;
                    while ((i = next.getAndIncrement()) < bodies.size()) {
                        Resp r = call(port, "POST", "/api/v1/loans", bodies.get(i));
                        lat.add(r.nanos() / 1e6);
                        synchronized (statuses) {
                            statuses.merge(r.status(), 1, Integer::sum);
                        }
                    }
                    return null;
                }));
            }
            long t0 = System.nanoTime();
            go.countDown();
            for (Future<?> f : fs) {
                f.get(120, TimeUnit.SECONDS);
            }
            double wall = (System.nanoTime() - t0) / 1e6;
            exec.shutdown();
            sampler.close();
            List<Double> s = new ArrayList<>(lat);
            Collections.sort(s);
            return new Run(wall, bodies.size() / (wall / 1000), PerfSupport.percentile(s, 50), PerfSupport.percentile(s, 95),
                    s.get(s.size() - 1), statuses, sampler.summary());
        }
    }

    private static List<String> hotBodies(long book, List<Long> members) {
        return members.stream().map(m -> borrowJson(book, m)).toList();
    }

    private static List<String> distinctBodies(List<Long> books, List<Long> members) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < members.size(); i++) {
            out.add(borrowJson(books.get(i), members.get(i)));
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------------ tests

    @Test
    void hotBookVersusDistinctBooks() throws Exception {
        int n = 240;
        load(distinctBodies(books(300, 5), members(300)), 8); // warm-up
        load(hotBodies(books(1, 1000).getFirst(), members(300)), 8); // warm-up
        for (int c : new int[] {8, 32}) {
            List<Run> hot = new ArrayList<>();
            List<Run> distinct = new ArrayList<>();
            for (int rep = 0; rep < 3; rep++) {
                Run h = load(hotBodies(books(1, 1000).getFirst(), members(n)), c);
                Run d = load(distinctBodies(books(n, 5), members(n)), c);
                hot.add(h);
                distinct.add(d);
                PerfSupport.write(OUT, String.format("C=%-2d rep%d HOT      n=%d %s", c, rep, n, h.line()));
                PerfSupport.write(OUT, String.format("C=%-2d rep%d DISTINCT n=%d %s", c, rep, n, d.line()));
            }
            PerfSupport.write(OUT, String.format("C=%-2d MEDIAN HOT      rps=%.1f p50=%.1f p95=%.1f | DISTINCT rps=%.1f p50=%.1f p95=%.1f",
                    c, PerfSupport.median(hot.stream().map(Run::rps).toList()), PerfSupport.median(hot.stream().map(Run::p50).toList()),
                    PerfSupport.median(hot.stream().map(Run::p95).toList()), PerfSupport.median(distinct.stream().map(Run::rps).toList()),
                    PerfSupport.median(distinct.stream().map(Run::p50).toList()), PerfSupport.median(distinct.stream().map(Run::p95).toList())));
            hot.forEach(r -> assertThat(r.statuses()).containsOnlyKeys(201));
            distinct.forEach(r -> assertThat(r.statuses()).containsOnlyKeys(201));
        }

        // Scarce hot book: 40 simultaneous borrows (distinct members) of a book with 10 copies.
        long scarce = books(1, 10).getFirst();
        Run s = load(hotBodies(scarce, members(40)), 40);
        PerfSupport.write(OUT, "SCARCE stock=10 n=40 C=40 " + s.line());
        assertThat(s.statuses()).containsEntry(201, 10).containsEntry(409, 30);
        assertInvariants();
    }

    @Test
    void memberQueueDoesNotBlockOtherMembersOfSameBook() throws Exception {
        long hot = books(1, 1000).getFirst();
        List<Long> others = members(40);
        long m1 = members(1).getFirst();
        // baseline: sequential borrows of the hot book by other members, nobody blocked
        List<Double> base = sequentialBorrows(hot, others.subList(0, 20));

        // (a) blocker holds M1; 3 borrows by M1 of the hot book queue on M1 holding NO book lock
        try (Connection blocker = PerfSupport.rawConnection(pg, "perfblocker")) {
            blocker.setAutoCommit(false);
            PerfSupport.exec(blocker, "SELECT id FROM member WHERE id = " + m1 + " FOR NO KEY UPDATE");
            List<CompletableFuture<Resp>> queued = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                queued.add(CompletableFuture.supplyAsync(() -> call(port, "POST", "/api/v1/loans", borrowJson(hot, m1))));
            }
            await(() -> lockWaiters() == 3, 5000);
            List<Double> during = sequentialBorrows(hot, others.subList(20, 40));
            blocker.rollback();
            List<Integer> m1Statuses = queued.stream().map(f -> f.join().status()).toList();
            PerfSupport.write(OUT, String.format("MEMBER-QUEUE baseline other-member borrows of hot book: p50=%.1fms max=%.1fms;"
                            + " while 3 M1 borrows queue on M1: p50=%.1fms max=%.1fms; M1 results after release=%s",
                    PerfSupport.median(base), Collections.max(base), PerfSupport.median(during), Collections.max(during), m1Statuses));
        }

        // (b) contrast: blocker holds the BOOK row -> other members' borrows of it do wait (expected serialisation)
        long m2 = members(1).getFirst();
        try (Connection blocker = PerfSupport.rawConnection(pg, "perfblocker")) {
            blocker.setAutoCommit(false);
            PerfSupport.exec(blocker, "SELECT id FROM book WHERE id = " + hot + " FOR NO KEY UPDATE");
            CompletableFuture<Resp> f = CompletableFuture.supplyAsync(() -> call(port, "POST", "/api/v1/loans", borrowJson(hot, m2)));
            await(() -> lockWaiters() == 1, 5000);
            long t0 = System.nanoTime();
            while (System.nanoTime() - t0 < 1_000_000_000L) {
                Thread.onSpinWait();
            }
            blocker.rollback();
            Resp r = f.join();
            PerfSupport.write(OUT, String.format("BOOK-HELD contrast: other-member borrow waited %.1fms (blocker held book ~1000ms) -> %d",
                    r.nanos() / 1e6, r.status()));
        }

        // (c) 10 queued borrows of ONE member (>= pool size): they hold every pooled connection while waiting on M1
        long m3 = members(1).getFirst();
        long unrelatedBook = books(1, 5).getFirst();
        long unrelatedMember = members(1).getFirst();
        long otherMember = members(1).getFirst();
        try (Connection blocker = PerfSupport.rawConnection(pg, "perfblocker")) {
            blocker.setAutoCommit(false);
            PerfSupport.exec(blocker, "SELECT id FROM member WHERE id = " + m3 + " FOR NO KEY UPDATE");
            long t0 = System.nanoTime();
            List<CompletableFuture<Resp>> queued = new ArrayList<>();
            ExecutorService ex = Executors.newFixedThreadPool(16);
            for (int i = 0; i < 10; i++) {
                queued.add(CompletableFuture.supplyAsync(() -> call(port, "POST", "/api/v1/loans", borrowJson(hot, m3)), ex));
            }
            await(() -> lockWaiters() == 10, 5000);
            double saturatedAt = (System.nanoTime() - t0) / 1e6;
            Map<String, CompletableFuture<Resp>> probes = probes(ex, hot, otherMember, unrelatedBook, unrelatedMember);
            Thread.sleep(7000); // hold M1 longer than lock_timeout (5s)
            blocker.rollback();
            StringBuilder sb = new StringBuilder(String.format(
                    "SAME-MEMBER QUEUE x10 (pool=10), M1 held 7s; saturated at %.0fms; probes started then:%n", saturatedAt));
            probes.forEach((k, f) -> sb.append(String.format("   probe %-34s -> %s in %.0fms%n", k, describe(f.join()), f.join().nanos() / 1e6)));
            sb.append("   M1 queued borrows: ").append(statusSummary(queued));
            PerfSupport.write(OUT, sb.toString());
            ex.shutdown();
        }
        assertInvariants();
    }

    @Test
    void hotBookBlockerWithMoreWaitersThanPool() throws Exception {
        for (long holdMs : new long[] {2000, 7000}) {
            long hot = books(1, 1000).getFirst();
            List<Long> ms = members(30);
            long unrelatedBook = books(1, 5).getFirst();
            long unrelatedMember = members(1).getFirst();
            long otherMember = members(1).getFirst();
            ExecutorService ex = Executors.newFixedThreadPool(40);
            try (Connection blocker = PerfSupport.rawConnection(pg, "perfblocker"); Sampler sampler = new Sampler()) {
                blocker.setAutoCommit(false);
                PerfSupport.exec(blocker, "SELECT id FROM book WHERE id = " + hot + " FOR NO KEY UPDATE");
                long t0 = System.nanoTime();
                List<CompletableFuture<Resp>> hotCalls = new ArrayList<>();
                for (Long m : ms) {
                    hotCalls.add(CompletableFuture.supplyAsync(() -> call(port, "POST", "/api/v1/loans", borrowJson(hot, m)), ex));
                }
                await(() -> lockWaiters() == 10 && pool.getThreadsAwaitingConnection() >= 20, 5000);
                double saturatedAt = (System.nanoTime() - t0) / 1e6;
                Map<String, CompletableFuture<Resp>> probes = probes(ex, hot, otherMember, unrelatedBook, unrelatedMember);
                long remaining = holdMs - (System.nanoTime() - t0) / 1_000_000;
                if (remaining > 0) {
                    Thread.sleep(remaining);
                }
                blocker.rollback();
                StringBuilder sb = new StringBuilder(String.format(
                        "POOL-EXHAUSTION hot book held %dms, 30 borrows of it; saturated (10 lock waiters, >=20 pool waiters) at %.0fms%n",
                        holdMs, saturatedAt));
                probes.forEach((k, f) -> sb.append(String.format("   probe %-34s -> %s in %.0fms%n", k, describe(f.join()), f.join().nanos() / 1e6)));
                sb.append("   hot borrows: ").append(statusSummary(hotCalls)).append(System.lineSeparator());
                sampler.close();
                sb.append("   ").append(sampler.summary());
                PerfSupport.write(OUT, sb.toString());
            } finally {
                ex.shutdown();
            }
        }
        assertInvariants();
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private static Map<String, CompletableFuture<Resp>> probes(ExecutorService ex, long hot, long otherMember,
                                                               long unrelatedBook, long unrelatedMember) {
        Map<String, CompletableFuture<Resp>> p = new java.util.LinkedHashMap<>();
        p.put("GET /books/{unrelated}", CompletableFuture.supplyAsync(() -> call(port, "GET", "/api/v1/books/" + unrelatedBook, null), ex));
        p.put("POST /loans unrelated book+member", CompletableFuture.supplyAsync(
                () -> call(port, "POST", "/api/v1/loans", borrowJson(unrelatedBook, unrelatedMember)), ex));
        p.put("POST /loans hot book, other member", CompletableFuture.supplyAsync(
                () -> call(port, "POST", "/api/v1/loans", borrowJson(hot, otherMember)), ex));
        p.put("GET /actuator/health/liveness", CompletableFuture.supplyAsync(() -> call(port, "GET", "/actuator/health/liveness", null), ex));
        p.put("GET /actuator/health", CompletableFuture.supplyAsync(() -> call(port, "GET", "/actuator/health", null), ex));
        return p;
    }

    private static String describe(Resp r) {
        String code = r.body() == null ? "" : r.body().replaceAll("(?s).*\"code\"\\s*:\\s*\"([A-Z_]+)\".*", "$1");
        return r.status() + (r.status() >= 400 && code.length() < 40 ? " " + code : "");
    }

    private static String statusSummary(List<CompletableFuture<Resp>> calls) {
        Map<String, List<Long>> byStatus = new TreeMap<>();
        for (CompletableFuture<Resp> f : calls) {
            Resp r = f.join();
            String code = r.body() == null ? "" : r.body().replaceAll("(?s).*\"code\"\\s*:\\s*\"([A-Z_]+)\".*", "$1");
            String key = r.status() + (r.status() >= 400 && code.length() < 40 ? " " + code : "");
            byStatus.computeIfAbsent(key, k -> new ArrayList<>()).add(r.nanos() / 1_000_000);
        }
        StringBuilder sb = new StringBuilder();
        byStatus.forEach((k, v) -> sb.append(String.format("[%s x%d, %d..%dms] ", k, v.size(), Collections.min(v), Collections.max(v))));
        return sb.toString();
    }

    private static List<Double> sequentialBorrows(long book, List<Long> members) {
        List<Double> lat = new ArrayList<>();
        for (Long m : members) {
            Resp r = call(port, "POST", "/api/v1/loans", borrowJson(book, m));
            assertThat(r.status()).isEqualTo(201);
            lat.add(r.nanos() / 1e6);
        }
        return lat;
    }

    private static long lockWaiters() {
        try {
            return PerfSupport.queryLong(admin,
                    "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND application_name = 'app'");
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void await(BooleanSupplier cond, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (!cond.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                throw new IllegalStateException("condition not reached within " + timeoutMs + "ms");
            }
            Thread.sleep(5);
        }
    }

    private static void assertInvariants() throws SQLException {
        assertThat(PerfSupport.queryLines(admin, "SELECT member_id::text FROM loan WHERE status = 'ACTIVE' GROUP BY member_id"
                + " HAVING count(*) > 3")).isEmpty();
        assertThat(PerfSupport.queryLines(admin, "SELECT b.id::text FROM book b LEFT JOIN loan l ON l.book_id = b.id AND"
                + " l.status = 'ACTIVE' GROUP BY b.id, b.total_copies, b.available_copies"
                + " HAVING b.available_copies <> b.total_copies - count(l.id)")).isEmpty();
        PerfSupport.write(OUT, "deadlocks(pg_stat_database)=" + PerfSupport.queryLines(admin,
                "SELECT deadlocks::text FROM pg_stat_database WHERE datname = current_database()"));
    }
}
