package az.library.management.schema;

import az.library.management.repository.AuthorRepository;
import az.library.management.repository.BookRepository;
import az.library.management.repository.MemberRepository;
import az.library.management.support.AbstractAcceptanceIT;
import az.library.management.support.AppInstance;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checks the Liquibase schema itself: the search queries can use the trigram indexes, the author tables have the
 * intended keys, the dev seed data never runs outside the dev profile, and with the dev profile it loads consistent rows.
 */
class SchemaIT extends AbstractAcceptanceIT {

    @Test
    void bookTextSearchUsesTheTrigramIndexes() throws SQLException {
        for (int i = 0; i < 50; i++) {
            db.book("Fixture title " + i, "Author " + i, "978-0-00-" + (1000 + i), 1, 1, false);
        }
        String sql = BookRepository.TEXT_SEARCH_SQL
                .replace(":isbnText", "'%9780001%'")
                .replace(":text", "'%nino%'")
                .replace(":archived", "CAST(NULL AS boolean)");

        // The author part is the EXISTS subquery on book_author/author: it must use the trigram index on author.
        assertThat(plan(sql)).contains("ix_book_title_trgm", "ix_author_full_name_trgm", "ix_book_isbn_trgm");
    }

    @Test
    void authorTextSearchUsesTheTrigramIndex() throws SQLException {
        for (int i = 0; i < 50; i++) {
            db.author("Author " + i);
        }
        String sql = AuthorRepository.TEXT_SEARCH_SQL.replace(":text", "'%ilyas%'");

        assertThat(plan(sql)).contains("ix_author_full_name_trgm");
    }

    @Test
    void authorTablesHaveTheIntendedKeysAndIndexes() {
        assertThat(db.queryStrings("SELECT pg_get_indexdef('uq_author_full_name'::regclass)"))
                .singleElement().asString().contains("UNIQUE INDEX", "lower((full_name)::text)");
        assertThat(db.queryStrings("SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conname = 'pk_book_author'"))
                .containsExactly("PRIMARY KEY (book_id, author_id)");
        // confdeltype: 'c' = ON DELETE CASCADE, 'r' = ON DELETE RESTRICT
        assertThat(db.queryStrings("SELECT confdeltype::text FROM pg_constraint WHERE conname = 'fk_book_author_book'"))
                .containsExactly("c");
        assertThat(db.queryStrings("SELECT confdeltype::text FROM pg_constraint WHERE conname = 'fk_book_author_author'"))
                .containsExactly("r");
        assertThat(db.queryStrings("SELECT indexname FROM pg_indexes WHERE tablename = 'book_author' ORDER BY indexname"))
                .containsExactly("ix_book_author_author_id", "pk_book_author");
        assertThat(db.queryStrings("SELECT column_name FROM information_schema.columns WHERE table_name = 'book' "
                + "AND column_name = 'author'")).as("the old text column is gone").isEmpty();
        assertThat(db.queryStrings("SELECT indexname FROM pg_indexes WHERE indexname = 'ix_book_author_trgm'")).isEmpty();
    }

    @Test
    void blankAuthorNamesAreRejectedByTheDatabase() {
        SQLException failure = db.executeExpectingFailure("INSERT INTO author (full_name) VALUES ('   ')");
        assertThat(failure != null).as("insert of a blank name fails").isTrue();
        // 23514 = check_violation (ck_author_full_name_not_blank)
        assertThat(failure.getSQLState()).isEqualTo("23514");
    }

    @Test
    void memberTextSearchUsesTheTrigramIndexes() throws SQLException {
        for (int i = 0; i < 50; i++) {
            db.member("Member " + i, "member" + i + "@example.az", true);
        }
        String sql = MemberRepository.TEXT_SEARCH_SQL
                .replace(":text", "'%aysel%'")
                .replace(":active", "true");

        assertThat(plan(sql)).contains("ix_member_full_name_trgm", "ix_member_email_trgm");
    }

    /** The plan with sequential scans disabled: on a tiny table PostgreSQL would otherwise (correctly) prefer them. */
    private static String plan(String sql) throws SQLException {
        try (Connection c = db.connection(); Statement st = c.createStatement()) {
            st.execute("SET enable_seqscan = off");
            List<String> lines = new ArrayList<>();
            try (ResultSet rs = st.executeQuery("EXPLAIN " + sql)) {
                while (rs.next()) {
                    lines.add(rs.getString(1));
                }
            }
            return String.join("\n", lines);
        }
    }

    @Test
    void seedDataDoesNotRunWithoutTheDevProfile() {
        assertThat(db.queryLong("SELECT count(*) FROM databasechangelog WHERE id = '100-seed-dev-data'")).isZero();
        assertThat(db.queryLong("SELECT count(*) FROM databasechangelog WHERE id = '006-create-search-indexes'")).isOne();
        assertThat(db.queryLong("SELECT count(*) FROM databasechangelog WHERE id = '007-create-author-search-index'")).isOne();
    }

    @Test
    void devProfileLoadsConsistentSeedRows() throws SQLException {
        db.execute("DROP DATABASE IF EXISTS seed_check");
        db.execute("CREATE DATABASE seed_check");
        String url = DATABASE.jdbcUrl().replace("/postgres?", "/seed_check?");
        try (AppInstance dev = AppInstance.start("--spring.datasource.url=" + url, "--spring.profiles.active=dev");
             Connection c = DriverManager.getConnection(url, DATABASE.username(), DATABASE.password());
             Statement st = c.createStatement()) {
            for (String table : List.of("book", "member", "app_user", "loan", "book_stock_adjustment")) {
                assertThat(count(st, "SELECT count(*) FROM " + table)).as(table).isEqualTo(4);
            }
            // One author per book, plus a second author for one book.
            assertThat(count(st, "SELECT count(*) FROM author")).isEqualTo(5);
            assertThat(count(st, "SELECT count(*) FROM book_author")).isEqualTo(5);
            assertThat(count(st, "SELECT count(*) FROM book b WHERE NOT EXISTS "
                    + "(SELECT 1 FROM book_author ba WHERE ba.book_id = b.id)")).as("books without an author").isZero();
            assertThat(count(st, "SELECT count(*) FROM (SELECT book_id FROM book_author GROUP BY book_id "
                    + "HAVING count(*) = 2) two")).as("books with two authors").isOne();
            // available = total - ACTIVE loans for every book
            assertThat(count(st, """
                    SELECT count(*) FROM book b
                    WHERE b.available_copies <> b.total_copies
                          - (SELECT count(*) FROM loan l WHERE l.book_id = b.id AND l.status = 'ACTIVE')
                    """)).isZero();
            // each book's latest stock adjustment records its current total
            assertThat(count(st, """
                    SELECT count(*) FROM book b
                    WHERE b.total_copies <> (SELECT a.total_copies_after FROM book_stock_adjustment a
                                             WHERE a.book_id = b.id ORDER BY a.id DESC LIMIT 1)
                    """)).isZero();
            assertThat(count(st, "SELECT count(*) FROM book WHERE available_copies = 0")).isOne();
            assertThat(count(st, "SELECT count(*) FROM book WHERE archived")).isOne();
            assertThat(count(st, "SELECT count(*) FROM member WHERE NOT active")).isOne();
            assertThat(count(st, "SELECT max(n) FROM (SELECT count(*) AS n FROM loan WHERE status = 'ACTIVE' GROUP BY member_id) x"))
                    .isEqualTo(3);
            assertThat(count(st, "SELECT count(*) FROM app_user WHERE role = 'LIBRARIAN'")).isOne();
            assertThat(count(st, "SELECT count(*) FROM loan WHERE status = 'ACTIVE' AND due_date < CURRENT_DATE")).as("overdue").isOne();
            assertThat(count(st, "SELECT count(*) FROM app_user WHERE password_hash LIKE '$2a$12$%'")).isEqualTo(4);
            assertThat(dev.api().get("/api/books/1").status()).isIn(200, 401);
        } finally {
            db.execute("DROP DATABASE IF EXISTS seed_check WITH (FORCE)");
        }
    }

    private static long count(Statement st, String sql) throws SQLException {
        try (ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }
}
