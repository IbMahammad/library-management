package az.library.management.performance;

import az.library.management.support.AppInstance;
import az.library.management.support.TestDatabase;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Scale audit: the real Hibernate SQL of every hot query, explained on a database with realistic volume
 * (100 000 books, ~200 000 book-author links, 30 000 authors, 20 000 members, 1 000 000 loans, 50 000 stock
 * adjustments). The data lives in its own database "scale_audit", never in the shared test database and never in seed
 * data. The plans and times are written to build/reports/scale-audit/scale-audit.txt.
 *
 * <p>Literal values stand for the JDBC parameters, as in the custom plan PostgreSQL makes for a prepared statement.
 * The assertions check the plan SHAPE (which index is used), never a time, so they do not depend on the machine.
 */
class ScaleAuditIT {

    private static final TestDatabase DATABASE = TestDatabase.get();
    private static final String URL = DATABASE.jdbcUrl().replace("/postgres?", "/scale_audit?");
    private static final Path REPORT = Path.of("build", "reports", "scale-audit", "scale-audit.txt");
    private static final StringBuilder report = new StringBuilder();

    /** The database's own current_date (the loans were generated with it), as a SQL literal. */
    private static String today;

    @BeforeAll
    static void createDatabaseWithRealisticVolume() throws SQLException {
        // Never fill the shared test database: stop if the URL did not change to the separate database.
        assertThat(URL).as("scale audit database URL").contains("/scale_audit?");
        try (Connection admin = DATABASE.newConnection(); Statement st = admin.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS scale_audit");
            st.execute("CREATE DATABASE scale_audit");
        }
        // The application itself runs the Liquibase changelog on the new database, then stops.
        try (AppInstance ignored = AppInstance.start("--spring.datasource.url=" + URL)) {
            // started = migrated
        }
        try (Connection c = connect(); Statement st = c.createStatement()) {
            // Test-only speed-up: no foreign-key triggers while generating rows that are valid by construction
            // (needs a superuser, which the embedded test server has). Switched back on before anything is measured.
            st.execute("SET session_replication_role = replica");
            st.execute("""
                    INSERT INTO author (full_name)
                    SELECT (ARRAY['Nizami','Fuzuli','Leo','Anna','Jane','Mark','Orhan','Chingiz','Elchin','Agatha',
                                  'George','Mary','Ernest','Franz','Albert','Gabriel','Haruki','Isabel','Victor','Toni'])
                               [1 + g % 20]
                           || ' ' ||
                           (ARRAY['Ganjavi','Tolstoy','Austen','Twain','Pamuk','Aitmatov','Afandiyev','Christie',
                                  'Orwell','Shelley','Hemingway','Kafka','Camus','Marquez','Murakami','Allende','Hugo',
                                  'Morrison','Mammadov','Aliyeva'])[1 + (g / 20) % 20]
                           || ' ' || g
                    FROM generate_series(1, 30000) g
                    """);
            st.execute("""
                    INSERT INTO book (title, isbn, total_copies, available_copies, archived)
                    SELECT (ARRAY['Silent','Lost','Golden','Dark','Last','Hidden','Broken','Red','Little','Endless',
                                  'Quiet','Wild','Secret','Old','New','Cold','Bright','Distant','Ancient','Final',
                                  'Burning','Frozen','Empty','Sacred','Stolen'])[1 + g % 25]
                           || ' ' ||
                           (ARRAY['River','Garden','City','Mountain','Sea','House','Road','Night','Kingdom','Island',
                                  'Forest','Letter','Winter','Summer','Song','Dream','Bridge','Tower','Shadow','Fire',
                                  'Stone','Mirror','Desert','Harbor','Valley','Storm','Promise','Journey','Window',
                                  'Station','Orchard','Lantern','Compass','Voyage','Archive','Library','Market',
                                  'Village','Palace','Nightingale'])[1 + (g / 25) % 40]
                           || ' ' || g,
                           CASE WHEN g % 10 = 0 THEN NULL ELSE '978' || lpad(g::text, 10, '0') END,
                           5, 5, g % 50 = 0
                    FROM generate_series(1, 100000) g
                    """);
            st.execute("""
                    INSERT INTO book_author (book_id, author_id)
                    SELECT b.id, 1 + (b.id * 7 + k * 9973) % 30000
                    FROM book b CROSS JOIN LATERAL generate_series(1, 1 + (b.id % 3)::int) k
                    ON CONFLICT DO NOTHING
                    """);
            st.execute("""
                    INSERT INTO member (full_name, email, active)
                    SELECT (ARRAY['Aysel','Murad','Leyla','Rashad','Nigar','Elvin','Gunel','Kamran','Sevinj','Tural'])
                               [1 + g % 10]
                           || ' ' ||
                           (ARRAY['Mammadov','Aliyeva','Huseynov','Hasanova','Guliyev','Ismayilova','Abbasov',
                                  'Rzayeva','Jafarov','Karimova'])[1 + (g / 10) % 10],
                           'member' || g || '@example.az',
                           g % 40 <> 0
                    FROM generate_series(1, 20000) g
                    """);
            // Loans in time order: the oldest 970 000 are RETURNED, the newest 30 000 are ACTIVE (1-2 per member,
            // never more than 3); an ACTIVE loan borrowed more than 14 days ago is overdue (about 7 500).
            st.execute("""
                    INSERT INTO loan (book_id, member_id, status, borrow_date, due_date, return_date)
                    SELECT 1 + (g * 7919) % 100000,
                           1 + g % 20000,
                           CASE WHEN g > 970000 THEN 'ACTIVE' ELSE 'RETURNED' END,
                           d.borrowed, d.borrowed + 14,
                           CASE WHEN g > 970000 THEN NULL ELSE d.borrowed + (g % 14)::int END
                    FROM generate_series(1::bigint, 1000000) g
                    CROSS JOIN LATERAL (SELECT CASE WHEN g > 970000 THEN current_date - (g % 20)::int
                                                    ELSE date '2019-01-01' + (g * 2555 / 1000000)::int
                                               END AS borrowed) d
                    """);
            st.execute("""
                    INSERT INTO book_stock_adjustment (book_id, type, copies, reason, total_copies_after,
                                                       available_copies_after)
                    SELECT 1 + (g * 31) % 100000, 'ADD', 1, 'New delivery ' || g, 5, 5
                    FROM generate_series(1, 50000) g
                    """);
            st.execute("SET session_replication_role = DEFAULT");
            today = "'" + oneLine(st, "SELECT current_date") + "'";
            // What autovacuum does on a live database: fresh statistics and a visibility map.
            st.execute("VACUUM ANALYZE");
            report.append("Rows: ").append(oneLine(st, """
                    SELECT 'book=' || (SELECT count(*) FROM book) || ' author=' || (SELECT count(*) FROM author)
                        || ' book_author=' || (SELECT count(*) FROM book_author)
                        || ' member=' || (SELECT count(*) FROM member) || ' loan=' || (SELECT count(*) FROM loan)
                        || ' ACTIVE=' || (SELECT count(*) FROM loan WHERE status = 'ACTIVE')
                        || ' overdue=' || (SELECT count(*) FROM loan WHERE status = 'ACTIVE' AND due_date < current_date)
                        || ' stock_adjustment=' || (SELECT count(*) FROM book_stock_adjustment)
                    """)).append("\n\nIndexes:\n");
            try (ResultSet rs = st.executeQuery("SELECT indexdef, pg_size_pretty(pg_relation_size(format('%I', indexname)::regclass)) "
                    + "FROM pg_indexes WHERE schemaname = 'public' "
                    + "AND tablename NOT LIKE 'databasechangelog%' ORDER BY tablename, indexname")) {
                while (rs.next()) {
                    report.append("  ").append(rs.getString(1)).append("  -- ").append(rs.getString(2)).append('\n');
                }
            }
            report.append("\npg_trgm available: ").append(oneLine(st,
                    "SELECT count(*) FROM pg_available_extensions WHERE name = 'pg_trgm'")).append('\n');
        }
    }

    @AfterAll
    static void writeReport() throws IOException {
        Files.createDirectories(REPORT.getParent());
        Files.writeString(REPORT, report);
    }

    // ------------------------------------------------------------------------------------------ loans

    @Test
    void countActiveLoans() throws SQLException {
        String plan = explain("countActiveLoans (borrow, after the member lock)", """
                select count(le1_0.id) from loan le1_0 where le1_0.member_id=4242 and le1_0.status='ACTIVE'
                """);
        assertThat(plan).contains("ix_loan_member_id_id").doesNotContain("Seq Scan");
    }

    @Test
    void loanListByMember() throws SQLException {
        assertThat(explain("loan list ?memberId=4242", loanSearch("4242", "null", "null", "")))
                .contains("ix_loan_member_id_id").doesNotContain("Seq Scan");
        assertThat(explain("loan list ?memberId=4242 (count)", loanCount("4242", "null", "null")))
                .contains("ix_loan_member_id_id").doesNotContain("Seq Scan");
    }

    @Test
    void loanListByStatus() throws SQLException {
        assertUsesLoanStatusIndex(explain("loan list ?status=ACTIVE", loanSearch("null", "'ACTIVE'", "null", "")));
        assertUsesLoanStatusIndex(explain("loan list ?status=ACTIVE (count)", loanCount("null", "'ACTIVE'", "null")));
        // 97% of loans are RETURNED, so walking the primary key finds the first 20 at once: no index needed.
        assertThat(explain("loan list ?status=RETURNED", loanSearch("null", "'RETURNED'", "null", "")))
                .doesNotContain("Seq Scan");
        // Counting 970 000 of 1 000 000 rows reads (almost) the whole table with or without an index; see the report.
        explain("loan list ?status=RETURNED (count)", loanCount("null", "'RETURNED'", "null"));
    }

    @Test
    void overdueLoans() throws SQLException {
        assertUsesLoanStatusIndex(explain("loan list ?overdue=true", loanSearch("null", "null", today, "")));
        assertUsesLoanStatusIndex(explain("loan list ?overdue=true (count)", loanCount("null", "null", today)));
    }

    @Test
    void unfilteredLoanList() throws SQLException {
        explain("loan list, no filter", loanSearch("null", "null", "null", ""));
        // Counting every row of a 1 000 000-row table: no index can make this cheap (see the proposals).
        explain("loan list, no filter (count)", loanCount("null", "null", "null"));
    }

    /**
     * The application sends JDBC parameters, not literals. After 5 executions of the same prepared statement
     * PostgreSQL may switch to ONE generic plan for all values, and "(? is null or col = ?)" cannot use an index
     * there. This records which plan PostgreSQL really chooses (auto mode, 6th execution) and the worst case
     * (force_generic_plan), for the ACTIVE-loan list and the member search. Report only: no assertion.
     */
    @Test
    void preparedStatementPlans() throws SQLException {
        String loan = "PREPARE loan_search(bigint, bigint, varchar, varchar, date, date, int) AS "
                + "select le1_0.id,le1_0.book_id,le1_0.borrow_date,le1_0.created_at,le1_0.due_date,le1_0.member_id,"
                + "le1_0.return_date,le1_0.status from loan le1_0 where ($1 is null or le1_0.member_id=$2) "
                + "and ($3 is null or le1_0.status=$4) and ($5 is null or (le1_0.status='ACTIVE' and le1_0.due_date<$6)) "
                + "order by le1_0.id fetch first $7 rows only";
        preparedPlan("loan list ?status=ACTIVE", loan, "loan_search(null, null, 'ACTIVE', 'ACTIVE', null, null, 20)");
        preparedPlan("loan list ?overdue=true", loan,
                "loan_search(null, null, null, null, " + today + ", " + today + ", 20)");
        String member = "PREPARE member_search(text, text, boolean, boolean, int) AS "
                + "select me1_0.id,me1_0.active,me1_0.created_at,me1_0.email,me1_0.full_name from member me1_0 "
                + "where (lower(me1_0.full_name) like lower(('%'||$1||'%')) escape '' "
                + "or lower(me1_0.email) like lower(('%'||$2||'%')) escape '') and ($3 is null or me1_0.active=$4) "
                + "order by me1_0.id fetch first $5 rows only";
        preparedPlan("member search q=member12345", member, "member_search('member12345', 'member12345', null, null, 20)");
        String memberCount = "PREPARE member_count(text, text, boolean, boolean) AS select count(*) from member me1_0 "
                + "where (lower(me1_0.full_name) like lower(('%'||$1||'%')) escape '' "
                + "or lower(me1_0.email) like lower(('%'||$2||'%')) escape '') and ($3 is null or me1_0.active=$4)";
        preparedPlan("member search q=member12345 (count)", memberCount,
                "member_count('member12345', 'member12345', null, null)");
        String author = "PREPARE author_search(text, int) AS select ae1_0.id,ae1_0.created_at,ae1_0.full_name "
                + "from author ae1_0 where lower(ae1_0.full_name) like lower(('%'||$1||'%')) escape '' "
                + "order by ae1_0.id fetch first $2 rows only";
        preparedPlan("author search q=tolstoy 1234", author, "author_search('tolstoy 1234', 20)");
        String authorCount = "PREPARE author_count(text) AS select count(*) from author ae1_0 "
                + "where lower(ae1_0.full_name) like lower(('%'||$1||'%')) escape ''";
        preparedPlan("author search q=tolstoy 1234 (count)", authorCount, "author_count('tolstoy 1234')");
        String bookWhere = "from book be1_0 where (lower(be1_0.title) like lower(('%'||$1||'%')) escape '' "
                + "or lower(be1_0.isbn) like lower(('%'||$2||'%')) escape '' "
                + "or be1_0.id in (select be2_0.id from book be2_0 join book_author a1_0 on be2_0.id=a1_0.book_id "
                + "join author a1_1 on a1_1.id=a1_0.author_id where lower(a1_1.full_name) like lower(('%'||$3||'%')) escape '')) "
                + "and ($4 is null or be1_0.archived=$5)";
        preparedPlan("book search q=tolstoy 1234", "PREPARE book_search(text, text, text, boolean, boolean, int) AS "
                        + "select be1_0.id,be1_0.archived,be1_0.available_copies,be1_0.created_at,be1_0.isbn,be1_0.title,"
                        + "be1_0.total_copies " + bookWhere + " order by be1_0.id fetch first $6 rows only",
                "book_search('tolstoy 1234', 'tolstoy 1234', 'tolstoy 1234', false, false, 20)");
        preparedPlan("book search q=tolstoy 1234 (count)",
                "PREPARE book_count(text, text, text, boolean, boolean) AS select count(be1_0.id) " + bookWhere,
                "book_count('tolstoy 1234', 'tolstoy 1234', 'tolstoy 1234', false, false)");
    }

    private static void preparedPlan(String label, String prepare, String execute) throws SQLException {
        for (String mode : new String[]{"auto", "force_generic_plan"}) {
            try (Connection c = connect(); Statement st = c.createStatement()) {
                st.execute("SET plan_cache_mode = " + mode);
                st.execute(prepare);
                for (int i = 0; i < 6; i++) {
                    st.execute("EXECUTE " + execute);
                }
                StringBuilder plan = new StringBuilder();
                try (ResultSet rs = st.executeQuery("EXPLAIN (ANALYZE, BUFFERS) EXECUTE " + execute)) {
                    while (rs.next()) {
                        plan.append(rs.getString(1)).append('\n');
                    }
                }
                synchronized (report) {
                    report.append("\n=== prepared, plan_cache_mode=").append(mode).append(": ").append(label)
                            .append(" ===\n").append(plan);
                }
            }
        }
    }

    @Test
    void deepLoanPage() throws SQLException {
        explain("loan list, page 4000 (offset 80 000)", loanSearch("null", "null", "null", " offset 80000 rows"));
    }

    // ------------------------------------------------------------------------------------------ books

    @Test
    void bookList() throws SQLException {
        explain("book list ?archived=false", """
                select be1_0.id,be1_0.archived,be1_0.available_copies,be1_0.created_at,be1_0.isbn,be1_0.title,
                be1_0.total_copies from book be1_0 where (false is null or be1_0.archived=false)
                order by be1_0.id fetch first 20 rows only
                """);
        explain("book list ?archived=false (count)",
                "select count(*) from book be1_0 where (false is null or be1_0.archived=false)");
    }

    @Test
    void bookSearch() throws SQLException {
        bookSearch("title, common word", "nightingale");
        bookSearch("title, rare", "orchard 4321");
        bookSearch("isbn", "0000054321");
        bookSearch("author", "tolstoy 1234");
        bookSearch("no match", "zzzz");
    }

    private void bookSearch(String label, String query) throws SQLException {
        // The SQL Hibernate generates for BookRepository.search (copied from the org.hibernate.SQL log; keep the two in
        // sync when the JPQL changes): the author part is an id subquery, not a join.
        String where = """
                from book be1_0
                where (lower(be1_0.title) like lower(('%%'||'%1$s'||'%%')) escape ''
                       or lower(be1_0.isbn) like lower(('%%'||'%1$s'||'%%')) escape ''
                       or be1_0.id in (select be2_0.id from book be2_0
                                       join book_author a1_0 on be2_0.id=a1_0.book_id
                                       join author a1_1 on a1_1.id=a1_0.author_id
                                       where lower(a1_1.full_name) like lower(('%%'||'%1$s'||'%%')) escape ''))
                  and (false is null or be1_0.archived=false)
                """.formatted(query);
        String list = explain("book search " + label + " q=" + query, "select be1_0.id,be1_0.archived,"
                + "be1_0.available_copies,be1_0.created_at,be1_0.isbn,be1_0.title,be1_0.total_copies "
                + where + " order by be1_0.id fetch first 20 rows only");
        String count = explain("book search " + label + " q=" + query + " (count)", "select count(be1_0.id) " + where);
        for (String plan : new String[]{list, count}) {
            // Matching authors are found with the trigram index; book_author and author are never read in full.
            assertThat(plan).contains("ix_author_full_name_trgm")
                    .doesNotContain("Seq Scan on book_author").doesNotContain("Seq Scan on author");
        }
    }

    // ------------------------------------------------------------------------------------------ members and authors

    @Test
    void memberSearch() throws SQLException {
        String where = """
                from member me1_0
                where (lower(me1_0.full_name) like lower(('%'||'aliyeva'||'%')) escape ''
                       or lower(me1_0.email) like lower(('%'||'aliyeva'||'%')) escape '')
                  and (null::boolean is null or me1_0.active=null::boolean)
                """;
        explain("member search q=aliyeva", "select me1_0.id,me1_0.active,me1_0.created_at,me1_0.email,"
                + "me1_0.full_name " + where + " order by me1_0.id fetch first 20 rows only");
        explain("member search q=aliyeva (count)", "select count(*) " + where);
        String rare = where.replace("aliyeva", "member12345");
        explain("member search q=member12345", "select me1_0.id " + rare + " order by me1_0.id fetch first 20 rows only");
        assertThat(explain("member search q=member12345 (count)", "select count(*) " + rare))
                .contains("ix_member_full_name_trgm", "ix_member_email_trgm").doesNotContain("Seq Scan on member");
    }

    @Test
    void authorSearch() throws SQLException {
        String where = "from author ae1_0 where lower(ae1_0.full_name) like lower(('%'||'tolstoy 1234'||'%')) escape ''";
        assertThat(explain("author search q=tolstoy 1234", "select ae1_0.id,ae1_0.created_at,ae1_0.full_name "
                + where + " order by ae1_0.id fetch first 20 rows only")).contains("ix_author_full_name_trgm");
        assertThat(explain("author search q=tolstoy 1234 (count)", "select count(*) " + where))
                .contains("ix_author_full_name_trgm").doesNotContain("Seq Scan on author");
    }

    // ------------------------------------------------------------------------------------------ locks and checks

    @Test
    void lockingReads() throws SQLException {
        for (String table : new String[]{"book", "member", "loan", "author"}) {
            assertThat(explain("findByIdForUpdate " + table,
                    "select * from " + table + " x1_0 where x1_0.id=4242 for no key update of x1_0"))
                    .contains("Index Scan using pk_" + table).doesNotContain("Seq Scan");
        }
    }

    @Test
    void existsChecks() throws SQLException {
        // Every check already had its index before the audit (006-indexes.yaml, 007-author.yaml).
        explain("existsByBookId (loan)", "select le1_0.id from loan le1_0 where le1_0.book_id=4242 fetch first 1 rows only");
        explain("existsByMemberId (loan)",
                "select le1_0.id from loan le1_0 where le1_0.member_id=4242 fetch first 1 rows only");
        explain("existsByAuthorsId (book)", "select be1_0.id from book be1_0 join book_author a1_0 "
                + "on be1_0.id=a1_0.book_id where a1_0.author_id=4242 fetch first 1 rows only");
        explain("existsByBookId (stock adjustment)",
                "select sae1_0.id from book_stock_adjustment sae1_0 where sae1_0.book_id=4242 fetch first 1 rows only");
    }

    @Test
    void stockHistory() throws SQLException {
        explain("stock history of a book", "select sae1_0.id,sae1_0.available_copies_after,sae1_0.book_id,"
                + "sae1_0.copies,sae1_0.created_at,sae1_0.reason,sae1_0.total_copies_after,sae1_0.type "
                + "from book_stock_adjustment sae1_0 where sae1_0.book_id=4242 order by sae1_0.id fetch first 20 rows only");
        explain("stock history of a book (count)",
                "select count(*) from book_stock_adjustment sae1_0 where sae1_0.book_id=4242");
    }

    // ------------------------------------------------------------------------------------------ helpers

    private static void assertUsesLoanStatusIndex(String plan) {
        assertThat(plan).contains("ix_loan_status_id").doesNotContain("Seq Scan on loan");
    }

    private static String loanSearch(String memberId, String status, String dueBefore, String offset) {
        return "select le1_0.id,le1_0.book_id,le1_0.borrow_date,le1_0.created_at,le1_0.due_date,le1_0.member_id,"
                + "le1_0.return_date,le1_0.status from loan le1_0 " + loanWhere(memberId, status, dueBefore)
                + " order by le1_0.id" + offset + " fetch first 20 rows only";
    }

    private static String loanCount(String memberId, String status, String dueBefore) {
        return "select count(*) from loan le1_0 " + loanWhere(memberId, status, dueBefore);
    }

    private static String loanWhere(String memberId, String status, String dueBefore) {
        return "where (" + memberId + "::bigint is null or le1_0.member_id=" + memberId + "::bigint)"
                + " and (" + status + "::varchar is null or le1_0.status=" + status + "::varchar)"
                + " and (cast(" + dueBefore + " as date) is null"
                + " or (le1_0.status='ACTIVE' and le1_0.due_date<" + dueBefore + "::date))";
    }

    /** EXPLAIN (ANALYZE, BUFFERS), run 3 times; the last (warm cache) run goes into the report and is returned. */
    static String explain(String label, String sql) throws SQLException {
        String plan = "";
        try (Connection c = connect(); Statement st = c.createStatement()) {
            for (int run = 0; run < 3; run++) {
                StringBuilder lines = new StringBuilder();
                try (ResultSet rs = st.executeQuery("EXPLAIN (ANALYZE, BUFFERS) " + sql)) {
                    while (rs.next()) {
                        lines.append(rs.getString(1)).append('\n');
                    }
                }
                plan = lines.toString();
            }
        }
        synchronized (report) {
            report.append("\n=== ").append(label).append(" ===\n").append(plan);
        }
        return plan;
    }

    private static Connection connect() throws SQLException {
        Connection connection = DriverManager.getConnection(URL, DATABASE.username(), DATABASE.password());
        try (Statement st = connection.createStatement()) {
            st.execute("SET statement_timeout = '300s'");
        }
        return connection;
    }

    private static String oneLine(Statement st, String sql) throws SQLException {
        try (ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }
}
