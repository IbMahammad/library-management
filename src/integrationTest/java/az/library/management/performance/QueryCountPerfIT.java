package az.library.management.performance;

import az.library.management.performance.PerfSupport.Resp;
import az.library.management.performance.PerfSupport.SqlCapture;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.context.ConfigurableApplicationContext;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static az.library.management.performance.PerfSupport.borrowJson;
import static az.library.management.performance.PerfSupport.call;
import static az.library.management.performance.PerfSupport.idOf;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Deliverable 1: statements per endpoint. Three independent counters per request:
 * <ul>
 *   <li>Hibernate StatementInspector: every SQL string Hibernate prepares (HQL and native).</li>
 *   <li>Hibernate Statistics: prepared statements, flushes, entity loads/fetches/inserts, transactions.</li>
 *   <li>PostgreSQL server log ({@code log_statement = all}): every statement the server actually received on the
 *       application's connections, including driver-issued ones (BEGIN/COMMIT/SHOW) that Hibernate never sees.</li>
 * </ul>
 * Requests are sequential; the measured window is delimited by marker statements on a separate raw connection.
 * Output: {@code build/perf/query-counts.txt}.
 */
@EnabledIfEnvironmentVariable(named = "LIBRARY_PERF", matches = "1", disabledReason = "opt-in: LIBRARY_PERF=1 (slow, timing-based)")
class QueryCountPerfIT {

    private static final String OUT = "query-counts.txt";
    private static final AtomicInteger MARK = new AtomicInteger();

    private static EmbeddedPostgres pg;
    private static ConfigurableApplicationContext app;
    private static Connection marker;
    private static Path pgLog;
    private static int port;
    private static Statistics stats;

    @BeforeAll
    static void start() throws Exception {
        Path logDir = Files.createTempDirectory("perf-pglog");
        pgLog = logDir.resolve("pg.log");
        pg = PerfSupport.startPostgres(String.join(System.lineSeparator(),
                "logging_collector = on",
                "log_directory = '" + logDir.toAbsolutePath().toString().replace('\\', '/') + "'",
                "log_filename = 'pg.log'",
                "log_rotation_age = 0",
                "log_statement = 'all'",
                "log_line_prefix = '%a@%p '"));
        app = PerfSupport.startApp(pg);
        port = PerfSupport.port(app);
        stats = PerfSupport.statistics(app);
        marker = PerfSupport.rawConnection(pg, "perfmark");
        PerfSupport.reset(OUT);
    }

    @AfterAll
    static void stop() throws Exception {
        if (marker != null) {
            marker.close();
        }
        if (app != null) {
            app.close();
        }
        if (pg != null) {
            pg.close();
        }
    }

    record Row(String label, int status, List<String> hibernateSql, Map<String, Long> stats, List<String> serverSql) {
    }

    private final Map<String, Row> rows = new LinkedHashMap<>();

    @Test
    void statementsPerEndpoint() throws Exception {
        runRound(0, false); // warm-up (JIT, pgjdbc statement cache, Hibernate query plan cache)
        runRound(1, true);

        StringBuilder sb = new StringBuilder();
        sb.append(String.format("%-46s %4s %4s %5s %5s %5s %5s %5s %4s %6s%n", "endpoint", "http", "hSQL", "prep",
                "flush", "eLoad", "eFtch", "eIns", "tx", "srvSQL"));
        for (Row r : rows.values()) {
            sb.append(String.format("%-46s %4d %4d %5d %5d %5d %5d %5d %4d %6d%n", r.label, r.status,
                    r.hibernateSql.size(), r.stats.get("prepare"), r.stats.get("flush"), r.stats.get("entityLoad"),
                    r.stats.get("entityFetch"), r.stats.get("entityInsert"), r.stats.get("tx"), r.serverSql.size()));
        }
        sb.append(System.lineSeparator()).append("hSQL=StatementInspector, prep=Statistics.prepareStatementCount, ")
                .append("srvSQL=statements logged by PostgreSQL on the app connections (incl. BEGIN/COMMIT/SHOW)")
                .append(System.lineSeparator()).append(System.lineSeparator());
        for (Row r : rows.values()) {
            sb.append("== ").append(r.label).append(" -> ").append(r.status).append(System.lineSeparator());
            r.hibernateSql.forEach(s -> sb.append("   H: ").append(s).append(System.lineSeparator()));
            r.serverSql.forEach(s -> sb.append("   S: ").append(s).append(System.lineSeparator()));
        }
        PerfSupport.write(OUT, sb.toString());

        // Regression checks (deterministic): statement budgets from docs/design/transactions.md.
        assertThat(rows.get("POST /loans (201)").hibernateSql).hasSize(5);
        assertThat(rows.get("POST /loans/{id}/return (200)").hibernateSql).hasSize(4);
        assertThat(rows.get("GET /loans/{id}").hibernateSql).hasSize(1);
        assertThat(rows.get("GET /loans?size=5 (full page)").hibernateSql).hasSize(2);
        assertThat(rows.get("GET /loans?size=100 (partial page)").hibernateSql).hasSize(1);
        rows.values().forEach(r -> assertThat(r.stats.get("entityFetch")).as(r.label + " lazy fetches").isZero());
    }

    private void runRound(int round, boolean record) throws Exception {
        String sfx = "r" + round + "-" + System.nanoTime();
        long bookA = idOf(measure(record, "POST /books (with isbn)", 201, "POST", "/api/v1/books",
                "{\"title\":\"Perf A\",\"author\":\"Auth\",\"isbn\":\"978" + (1000000 + round) + "001\",\"totalCopies\":10}"));
        long bookB = idOf(measure(record, "POST /books (no isbn)", 201, "POST", "/api/v1/books",
                "{\"title\":\"Perf B\",\"author\":\"Auth\",\"totalCopies\":1}"));
        long m1 = idOf(measure(record, "POST /members", 201, "POST", "/api/v1/members",
                "{\"fullName\":\"Perf One\",\"email\":\"one-" + sfx + "@example.com\"}"));
        long m2 = idOf(call(port, "POST", "/api/v1/members",
                "{\"fullName\":\"Perf Two\",\"email\":\"two-" + sfx + "@example.com\"}"));
        // filler so that list pages of size 5 are full
        for (int i = 0; i < 6; i++) {
            call(port, "POST", "/api/v1/books", "{\"title\":\"Filler\",\"author\":\"Auth\",\"totalCopies\":3}");
        }

        measure(record, "GET /books/{id}", 200, "GET", "/api/v1/books/" + bookA, null);
        measure(record, "GET /members/{id}", 200, "GET", "/api/v1/members/" + m1, null);
        measure(record, "GET /books?size=5 (full page)", 200, "GET", "/api/v1/books?page=0&size=5", null);
        measure(record, "GET /books?size=100 (partial page)", 200, "GET", "/api/v1/books?page=0&size=100", null);
        measure(record, "GET /members?size=1 (full page)", 200, "GET", "/api/v1/members?page=0&size=1", null);

        long loan1 = idOf(measure(record, "POST /loans (201)", 201, "POST", "/api/v1/loans", borrowJson(bookA, m1)));
        call(port, "POST", "/api/v1/loans", borrowJson(bookB, m2)); // bookB stock -> 0
        measure(record, "POST /loans (409 unavailable)", 409, "POST", "/api/v1/loans", borrowJson(bookB, m1));
        call(port, "POST", "/api/v1/loans", borrowJson(bookA, m1));
        call(port, "POST", "/api/v1/loans", borrowJson(bookA, m1));
        measure(record, "POST /loans (409 limit)", 409, "POST", "/api/v1/loans", borrowJson(bookA, m1));
        measure(record, "POST /loans (404 member)", 404, "POST", "/api/v1/loans", borrowJson(bookA, 99_999_999L));

        measure(record, "POST /loans/{id}/return (200)", 200, "POST", "/api/v1/loans/" + loan1 + "/return", null);
        measure(record, "POST /loans/{id}/return (409)", 409, "POST", "/api/v1/loans/" + loan1 + "/return", null);
        measure(record, "GET /loans/{id}", 200, "GET", "/api/v1/loans/" + loan1, null);

        measure(record, "GET /loans?size=5 (full page)", 200, "GET", "/api/v1/loans?page=0&size=5", null);
        measure(record, "GET /loans?size=100 (partial page)", 200, "GET", "/api/v1/loans?page=0&size=100", null);
        measure(record, "GET /loans?memberId&size=2 (full)", 200, "GET", "/api/v1/loans?memberId=" + m1 + "&size=2", null);
        measure(record, "GET /loans?status=ACTIVE&size=2 (full)", 200, "GET", "/api/v1/loans?status=ACTIVE&size=2", null);
        measure(record, "GET /loans?memberId&status=ACTIVE&size=2", 200, "GET",
                "/api/v1/loans?memberId=" + m1 + "&status=ACTIVE&size=2", null);
        measure(record, "GET /loans?status=RETURNED&size=1 (full)", 200, "GET", "/api/v1/loans?status=RETURNED&size=1", null);
    }

    private Resp measure(boolean record, String label, int expected, String method, String path, String body)
            throws Exception {
        SqlCapture.drain();
        stats.clear();
        int n = MARK.incrementAndGet();
        PerfSupport.exec(marker, "SELECT 'perfmark-begin-" + n + "'");
        Resp r = call(port, method, path, body);
        PerfSupport.exec(marker, "SELECT 'perfmark-end-" + n + "'");
        assertThat(r.status()).as(label + " " + r.body()).isEqualTo(expected);
        if (record) {
            Map<String, Long> s = new LinkedHashMap<>();
            s.put("prepare", stats.getPrepareStatementCount());
            s.put("flush", stats.getFlushCount());
            s.put("entityLoad", stats.getEntityLoadCount());
            s.put("entityFetch", stats.getEntityFetchCount());
            s.put("entityInsert", stats.getEntityInsertCount());
            s.put("tx", stats.getTransactionCount());
            rows.put(label, new Row(label, r.status(), SqlCapture.drain(), s, serverStatements(n)));
        }
        return r;
    }

    /** App-connection statements the server logged between the two markers. */
    private static List<String> serverStatements(int n) throws Exception {
        String begin = "perfmark-begin-" + n + "'";
        String end = "perfmark-end-" + n + "'";
        List<String> lines = List.of();
        for (int i = 0; i < 100; i++) { // the logging collector writes asynchronously
            lines = Files.exists(pgLog) ? Files.readAllLines(pgLog, StandardCharsets.UTF_8) : List.of();
            if (lines.stream().anyMatch(l -> l.contains(end))) {
                break;
            }
            Thread.sleep(20);
        }
        List<String> out = new ArrayList<>();
        boolean inside = false;
        for (String l : lines) {
            if (l.contains(begin)) {
                inside = true;
                continue;
            }
            if (l.contains(end)) {
                break;
            }
            if (inside && l.startsWith("app@") && (l.contains("LOG:  execute") || l.contains("LOG:  statement:"))) {
                out.add(l.replaceFirst("^app@\\d+ ", "").replaceFirst("LOG:  ", ""));
            }
        }
        return out;
    }
}
