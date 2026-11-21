package az.library.management.performance;

import az.library.management.performance.PerfSupport.Resp;
import az.library.management.performance.PerfSupport.SqlCapture;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.context.ConfigurableApplicationContext;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Deliverable 3: EXPLAIN (ANALYZE, BUFFERS) of the hot queries at a realistic volume: 10k books, 5k members, 100k
 * loans (92.5k RETURNED history spread over two years, 7.5k ACTIVE = members with 0..3 active loans, the most recent
 * ids). The loan-search SQL is taken verbatim from the Hibernate StatementInspector and explained three ways:
 * custom plan (parameters known), generic plan (what a server-side prepared statement may switch to after pgjdbc's
 * prepareThreshold=5), and plan_cache_mode=auto after a realistic mix of executions. Output: {@code build/perf/explain.txt}.
 */
@EnabledIfEnvironmentVariable(named = "LIBRARY_PERF", matches = "1", disabledReason = "opt-in: LIBRARY_PERF=1 (slow, timing-based)")
class ExplainPerfIT {

    private static final String OUT = "explain.txt";

    private static EmbeddedPostgres pg;
    private static ConfigurableApplicationContext app;
    private static int port;
    private static Connection c;
    private final StringBuilder summary = new StringBuilder();

    @BeforeAll
    static void start() throws Exception {
        pg = PerfSupport.startPostgres(null);
        app = PerfSupport.startApp(pg);
        port = PerfSupport.port(app);
        c = PerfSupport.rawConnection(pg, "perfexplain");
        PerfSupport.reset(OUT);
        seed();
    }

    @AfterAll
    static void stop() throws Exception {
        if (c != null) {
            c.close();
        }
        if (app != null) {
            app.close();
        }
        if (pg != null) {
            pg.close();
        }
    }

    private static void seed() throws SQLException {
        long t0 = System.nanoTime();
        PerfSupport.exec(c, "SELECT setseed(0.42)");
        PerfSupport.exec(c, """
                INSERT INTO book (title, author, total_copies, available_copies, created_at)
                SELECT 'Book ' || g, 'Author ' || (g % 2000), 1 + (g % 10), 1 + (g % 10), now()
                FROM generate_series(1, 10000) g""");
        PerfSupport.exec(c, """
                INSERT INTO member (full_name, email, created_at)
                SELECT 'Member ' || g, 'member' || g || '@x.io', now() FROM generate_series(1, 5000) g""");
        PerfSupport.exec(c, """
                INSERT INTO loan (book_id, member_id, status, active_slot, borrow_date, return_date, created_at)
                SELECT 1 + floor(random() * 10000)::int, 1 + floor(random() * 5000)::int, 'RETURNED', 1 + (g % 3),
                       d, d + (1 + floor(random() * 30)::int), d::timestamptz
                FROM (SELECT g, DATE '2024-11-01' + (g * 730 / 92500) AS d FROM generate_series(1, 92500) g) x""");
        PerfSupport.exec(c, """
                INSERT INTO loan (book_id, member_id, status, active_slot, borrow_date, return_date, created_at)
                SELECT 1 + floor(random() * 10000)::int, m.id, 'ACTIVE', s, DATE '2026-11-01' + floor(random() * 15)::int,
                       NULL, now()
                FROM member m CROSS JOIN generate_series(1, 3) s
                WHERE s <= m.id % 4
                ORDER BY random()""");
        PerfSupport.exec(c, """
                UPDATE book b SET total_copies = greatest(b.total_copies, a.cnt),
                                  available_copies = greatest(b.total_copies, a.cnt) - a.cnt
                FROM (SELECT book_id, count(*) AS cnt FROM loan WHERE status = 'ACTIVE' GROUP BY book_id) a
                WHERE a.book_id = b.id""");
        PerfSupport.exec(c, "VACUUM (ANALYZE) book, member, loan");
        PerfSupport.write(OUT, String.format("seeded in %.0fms: %s", (System.nanoTime() - t0) / 1e6, PerfSupport.queryLines(c,
                "SELECT 'books=' || (SELECT count(*) FROM book) || ' members=' || (SELECT count(*) FROM member) || ' loans='"
                        + " || (SELECT count(*) FROM loan) || ' active=' || (SELECT count(*) FROM loan WHERE status = 'ACTIVE')"
                        + " || ' minActiveId=' || (SELECT min(id) FROM loan WHERE status = 'ACTIVE')"
                        + " || ' loanTable=' || pg_size_pretty(pg_total_relation_size('loan'))")));
    }

    // -------------------------------------------------------------------------------------------------- tests

    @Test
    void explainHotQueries() throws Exception {
        // ---- verbatim Hibernate SQL of the loan search (page 0, deep page) and its count query
        SqlCapture.drain();
        call("/api/v1/loans?status=ACTIVE&page=0&size=20");
        call("/api/v1/loans?page=4999&size=20");
        List<String> captured = SqlCapture.drain();
        String page0 = captured.stream().filter(s -> s.startsWith("select le1_0.id") && !s.contains("offset")).findFirst().orElseThrow();
        String pageN = captured.stream().filter(s -> s.startsWith("select le1_0.id") && s.contains("offset")).findFirst().orElseThrow();
        String count = captured.stream().filter(s -> s.startsWith("select count(le1_0.id) from loan")).findFirst().orElseThrow();
        PerfSupport.write(OUT, "PAGE0 SQL: " + page0 + "\nPAGEN SQL: " + pageN + "\nCOUNT SQL: " + count + "\n");

        prepare("page0", "bigint, bigint, varchar, varchar, int", page0);
        prepare("pagen", "bigint, bigint, varchar, varchar, int, int", pageN);
        prepare("cnt", "bigint, bigint, varchar, varchar", count);

        long mem = 2; // member with 2 ACTIVE loans and ~18 RETURNED
        Map<String, String[]> variants = new LinkedHashMap<>();
        variants.put("no filter", new String[] {"NULL", "NULL", "NULL", "NULL"});
        variants.put("memberId", new String[] {"" + mem, "" + mem, "NULL", "NULL"});
        variants.put("status=ACTIVE", new String[] {"NULL", "NULL", "'ACTIVE'", "'ACTIVE'"});
        variants.put("status=RETURNED", new String[] {"NULL", "NULL", "'RETURNED'", "'RETURNED'"});
        variants.put("memberId+ACTIVE", new String[] {"" + mem, "" + mem, "'ACTIVE'", "'ACTIVE'"});

        for (String mode : new String[] {"force_custom_plan", "force_generic_plan"}) {
            PerfSupport.exec(c, "SET plan_cache_mode = " + mode);
            for (Map.Entry<String, String[]> v : variants.entrySet()) {
                String args = String.join(", ", v.getValue());
                explain("search page0 " + v.getKey() + " [" + mode + "]", "EXECUTE page0(" + args + ", 20)");
                explain("search count " + v.getKey() + " [" + mode + "]", "EXECUTE cnt(" + args + ")");
            }
            explain("search page 4999 (offset 99980) no filter [" + mode + "]", "EXECUTE pagen(NULL, NULL, NULL, NULL, 99980, 20)");
        }

        // plan_cache_mode = auto after a realistic mix (members' "my loans" dominate), as on a pooled connection
        PerfSupport.exec(c, "DEALLOCATE ALL");
        PerfSupport.exec(c, "SET plan_cache_mode = auto");
        prepare("page0", "bigint, bigint, varchar, varchar, int", page0);
        prepare("cnt", "bigint, bigint, varchar, varchar", count);
        for (int i = 0; i < 6; i++) {
            PerfSupport.exec(c, "EXECUTE page0(" + (10 + i) + ", " + (10 + i) + ", NULL, NULL, 20)");
            PerfSupport.exec(c, "EXECUTE cnt(" + (10 + i) + ", " + (10 + i) + ", NULL, NULL)");
        }
        for (Map.Entry<String, String[]> v : variants.entrySet()) {
            String args = String.join(", ", v.getValue());
            explain("search page0 " + v.getKey() + " [auto after 6x memberId]", "EXECUTE page0(" + args + ", 20)");
            explain("search count " + v.getKey() + " [auto after 6x memberId]", "EXECUTE cnt(" + args + ")");
        }
        PerfSupport.exec(c, "DEALLOCATE ALL");

        // adversarial priming: the same statement first served 6x for status=RETURNED (custom cost close to generic)
        for (String[] prime : new String[][] {{"NULL", "NULL", "'RETURNED'", "'RETURNED'"}, {"NULL", "NULL", "NULL", "NULL"}}) {
            String primeLabel = prime[2].equals("NULL") ? "no filter" : "RETURNED";
            prepare("page0", "bigint, bigint, varchar, varchar, int", page0);
            prepare("cnt", "bigint, bigint, varchar, varchar", count);
            for (int i = 0; i < 6; i++) {
                PerfSupport.exec(c, "EXECUTE page0(" + String.join(", ", prime) + ", 20)");
                PerfSupport.exec(c, "EXECUTE cnt(" + String.join(", ", prime) + ")");
            }
            for (String key : new String[] {"memberId", "memberId+ACTIVE", "status=ACTIVE"}) {
                String args = String.join(", ", variants.get(key));
                explain("search page0 " + key + " [auto after 6x " + primeLabel + "]", "EXECUTE page0(" + args + ", 20)");
                explain("search count " + key + " [auto after 6x " + primeLabel + "]", "EXECUTE cnt(" + args + ")");
            }
            PerfSupport.exec(c, "DEALLOCATE ALL");
        }
        PerfSupport.exec(c, "RESET plan_cache_mode");

        // ---- findActiveSlots (verbatim native SQL), member with 2 and with 3 ACTIVE loans
        String slot = "SELECT CAST(active_slot AS integer) FROM loan WHERE member_id = %s AND status = 'ACTIVE'";
        explain("findActiveSlots member 2 (2 active)", String.format(slot, "2"));
        explain("findActiveSlots member 3 (3 active, limit reached)", String.format(slot, "3"));
        prepare("slot", "bigint", String.format(slot, "$1"));
        PerfSupport.exec(c, "SET plan_cache_mode = force_generic_plan");
        explain("findActiveSlots member 3 [force_generic_plan]", "EXECUTE slot(3)");
        PerfSupport.exec(c, "RESET plan_cache_mode");
        PerfSupport.exec(c, "DEALLOCATE ALL");

        // ---- book / member list count (every full page)
        explain("count(book) per GET /books page", "select count(b1_0.id) from book b1_0");
        explain("book page 0", "select b1_0.id,b1_0.author,b1_0.available_copies,b1_0.created_at,b1_0.isbn,b1_0.title,"
                + "b1_0.total_copies from book b1_0 order by b1_0.id offset 0 rows fetch first 20 rows only");

        // ---- FK checks: the INSERT's FK triggers (KEY SHARE on book/member) and RESTRICT lookups on loan
        c.setAutoCommit(false);
        try {
            explain("loan INSERT (FK trigger timings)", "INSERT INTO loan (book_id, member_id, status, active_slot,"
                    + " borrow_date, created_at) VALUES (17, 4, 'ACTIVE', 1, DATE '2026-11-16', now())");
        } finally {
            c.rollback();
        }
        try {
            PerfSupport.exec(c, "INSERT INTO book (title, author, total_copies, available_copies) VALUES ('x', 'y', 1, 1)");
            explain("DELETE book without loans (fk_loan_book RESTRICT check)", "DELETE FROM book WHERE id = (SELECT max(id) FROM book)");
        } finally {
            c.rollback();
        }
        long t0 = System.nanoTime();
        String err;
        try {
            PerfSupport.exec(c, "DELETE FROM member WHERE id = 2");
            err = "no error";
        } catch (SQLException e) {
            err = e.getSQLState();
        } finally {
            c.rollback();
            c.setAutoCommit(true);
        }
        record("DELETE member with loans -> " + err, (System.nanoTime() - t0) / 1e6, "(wall clock, JDBC)");
        explain("RI lookup by book_id", "SELECT 1 FROM ONLY loan x WHERE book_id = 17 FOR KEY SHARE OF x");
        explain("RI lookup by member_id", "SELECT 1 FROM ONLY loan x WHERE member_id = 2 FOR KEY SHARE OF x");

        // ---- reconciliation (ops/test only)
        explain("reconciliation: stock invariant", "SELECT b.id FROM book b LEFT JOIN loan l ON l.book_id = b.id AND"
                + " l.status = 'ACTIVE' GROUP BY b.id, b.total_copies, b.available_copies"
                + " HAVING b.available_copies <> b.total_copies - count(l.id)");

        // ---- candidate fixes, validated on this test database only (dropped again before the HTTP measurements)
        PerfSupport.exec(c, "CREATE INDEX ix_perf_loan_active_id ON loan (id) WHERE status = 'ACTIVE'");
        PerfSupport.exec(c, "ANALYZE loan");
        prepare("page0", "bigint, bigint, varchar, varchar, int", page0);
        prepare("cnt", "bigint, bigint, varchar, varchar", count);
        PerfSupport.exec(c, "SET plan_cache_mode = force_custom_plan");
        explain("FIX partial index (id) WHERE ACTIVE: page0 status=ACTIVE", "EXECUTE page0(NULL, NULL, 'ACTIVE', 'ACTIVE', 20)");
        explain("FIX partial index (id) WHERE ACTIVE: count status=ACTIVE", "EXECUTE cnt(NULL, NULL, 'ACTIVE', 'ACTIVE')");
        PerfSupport.exec(c, "RESET plan_cache_mode");
        PerfSupport.exec(c, "DEALLOCATE ALL");
        PerfSupport.exec(c, "DROP INDEX ix_perf_loan_active_id");
        PerfSupport.exec(c, "ANALYZE loan");
        explain("FIX keyset instead of offset 99980", "select l1_0.id,l1_0.active_slot,l1_0.book_id,l1_0.borrow_date,"
                + "l1_0.created_at,l1_0.member_id,l1_0.return_date,l1_0.status from loan l1_0 where l1_0.id > 99980"
                + " order by l1_0.id fetch first 20 rows only");
        explain("FIX dedicated SQL for memberId (no null-guards), generic-safe", "select l1_0.id from loan l1_0"
                + " where l1_0.member_id = 2 order by l1_0.id fetch first 20 rows only");

        // ---- end-to-end HTTP latency per list variant (real app, real pgjdbc prepared-statement/plan-cache path)
        Map<String, String> http = new LinkedHashMap<>();
        http.put("GET /loans?memberId=2", "/api/v1/loans?memberId=2&size=20");
        http.put("GET /loans?memberId=2&status=ACTIVE", "/api/v1/loans?memberId=2&status=ACTIVE&size=20");
        http.put("GET /loans (no filter)", "/api/v1/loans?size=20");
        http.put("GET /loans?status=ACTIVE", "/api/v1/loans?status=ACTIVE&size=20");
        http.put("GET /loans?status=RETURNED", "/api/v1/loans?status=RETURNED&size=20");
        http.put("GET /loans?page=4999", "/api/v1/loans?page=4999&size=20");
        http.put("GET /books (count 10k)", "/api/v1/books?size=20");
        http.put("GET /loans/{id}", "/api/v1/loans/50000");
        Map<String, List<Double>> lat = new LinkedHashMap<>();
        for (int round = 0; round < 15; round++) {
            for (Map.Entry<String, String> e : http.entrySet()) {
                Resp r = call(e.getValue());
                if (round >= 3) {
                    lat.computeIfAbsent(e.getKey(), k -> new ArrayList<>()).add(r.nanos() / 1e6);
                }
            }
        }
        StringBuilder sb = new StringBuilder("\nHTTP latency, 12 measured rounds after 3 warm-up rounds, variants interleaved:\n");
        lat.forEach((k, v) -> {
            List<Double> s = new ArrayList<>(v);
            java.util.Collections.sort(s);
            sb.append(String.format("  %-38s p50=%7.2fms max=%7.2fms%n", k, PerfSupport.percentile(s, 50), s.getLast()));
        });
        PerfSupport.write(OUT, "\n===== SUMMARY =====\n" + summary + sb);
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private static Resp call(String path) {
        Resp r = PerfSupport.call(port, "GET", path, null);
        assertThat(r.status()).as(path).isEqualTo(200);
        return r;
    }

    private static void prepare(String name, String types, String sql) throws SQLException {
        int[] n = {0};
        StringBuilder out = new StringBuilder();
        for (char ch : sql.toCharArray()) {
            out.append(ch == '?' ? "$" + (++n[0]) : String.valueOf(ch));
        }
        PerfSupport.exec(c, "PREPARE " + name + "(" + types + ") AS " + out);
    }

    private void explain(String label, String sql) throws SQLException {
        List<String> plan = PerfSupport.queryLines(c, "EXPLAIN (ANALYZE, BUFFERS) " + sql);
        PerfSupport.write(OUT, "---- " + label + "\n" + String.join("\n", plan) + "\n");
        double exec = plan.stream().filter(l -> l.startsWith("Execution Time")).findFirst()
                .map(l -> Double.parseDouble(l.replaceAll("[^0-9.]", ""))).orElse(Double.NaN);
        String top = plan.stream().filter(l -> l.contains("Scan") || l.contains("Aggregate") || l.contains("Result"))
                .limit(2).map(l -> l.trim().replaceAll("\\s+\\(cost.*", "").replaceAll("\\s+\\(actual.*", ""))
                .reduce((a, b) -> a + " / " + b).orElse(plan.getFirst());
        String rowsRemoved = plan.stream().filter(l -> l.contains("Rows Removed by Filter")).findFirst()
                .map(String::trim).orElse("");
        record(label, exec, top + (rowsRemoved.isEmpty() ? "" : " [" + rowsRemoved + "]"));
    }

    private void record(String label, double ms, String detail) {
        summary.append(String.format("%-62s %9.3fms  %s%n", label, ms, detail));
    }
}
