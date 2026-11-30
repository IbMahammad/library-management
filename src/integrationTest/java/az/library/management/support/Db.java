package az.library.management.support;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * JDBC helper on SEPARATE connections (never the application's transaction or pool). Every call opens a fresh
 * connection in autocommit mode, so fixtures are committed before any worker starts, and every read sees the latest
 * committed state in a new transaction.
 */
public final class Db {

    /** Fixture borrow dates are far in the past so a return under any test clock satisfies return_date >= borrow_date. */
    public static final LocalDate OLD_BORROW_DATE = LocalDate.of(2026, 1, 1);

    private static final AtomicInteger SEQ = new AtomicInteger();

    private final TestDatabase database;

    public Db(TestDatabase database) {
        this.database = database;
    }

    private Connection connection() {
        return database.newConnection();
    }

    // ------------------------------------------------------------------------------------------ reset

    /** Every application table (TRUNCATE of several tables at once handles the foreign keys between them). */
    public void truncateAll() {
        execute("TRUNCATE app_user, book_stock_adjustment, loan, book_author, author, member, book RESTART IDENTITY");
    }

    // ------------------------------------------------------------------------------------------ fixtures

    /** Book with {@code totalCopies} copies, all on the shelf. */
    public long book(int totalCopies) {
        return book("Fixture book " + SEQ.incrementAndGet(), totalCopies, totalCopies);
    }

    public long book(String title, int totalCopies, int availableCopies) {
        return book(title, "Fixture Author", null, totalCopies, availableCopies, false);
    }

    /**
     * Book with every column chosen by the test ({@code isbn} may be null), linked to the author named
     * {@code authorName} (created on first use).
     */
    public long book(String title, String authorName, String isbn, int totalCopies, int availableCopies, boolean archived) {
        long bookId = queryLong("INSERT INTO book (title, isbn, total_copies, available_copies, archived) "
                + "VALUES (?, ?, ?, ?, ?) RETURNING id", title, isbn, totalCopies, availableCopies, archived);
        linkAuthor(bookId, authorNamed(authorName));
        return bookId;
    }

    /** A new author row. */
    public long author(String fullName) {
        return queryLong("INSERT INTO author (full_name) VALUES (?) RETURNING id", fullName);
    }

    /** The author with this name (compared like the unique index: lower(full_name)), created when missing. */
    public long authorNamed(String fullName) {
        return queryLong("""
                WITH inserted AS (
                    INSERT INTO author (full_name) VALUES (?) ON CONFLICT ((lower(full_name))) DO NOTHING RETURNING id)
                SELECT id FROM inserted
                UNION ALL
                SELECT id FROM author WHERE lower(full_name) = lower(?)
                LIMIT 1
                """, fullName, fullName);
    }

    public void linkAuthor(long bookId, long authorId) {
        queryLong("INSERT INTO book_author (book_id, author_id) VALUES (?, ?) RETURNING book_id", bookId, authorId);
    }

    /** Archived book with {@code totalCopies} copies, all on the shelf. */
    public long archivedBook(int totalCopies) {
        return book("Archived fixture book " + SEQ.incrementAndGet(), "Fixture Author", null, totalCopies, totalCopies,
                true);
    }

    public long member() {
        int n = SEQ.incrementAndGet();
        return member("Fixture Member " + n, "fixture" + n + "@example.az", true);
    }

    /** Member with every column chosen by the test ({@code email} must be lower-case). */
    public long member(String fullName, String email, boolean active) {
        return queryLong("INSERT INTO member (full_name, email, active) VALUES (?, ?, ?) RETURNING id",
                fullName, email, active);
    }

    /** Login account; {@code memberId} is null for a LIBRARIAN. */
    public long appUser(String username, String passwordHash, String role, Long memberId, boolean enabled) {
        return queryLong("INSERT INTO app_user (username, password_hash, role, member_id, enabled) VALUES (?, ?, ?, ?, ?) "
                + "RETURNING id", username, passwordHash, role, memberId, enabled);
    }

    public long inactiveMember() {
        int n = SEQ.incrementAndGet();
        return member("Inactive Member " + n, "inactive" + n + "@example.az", false);
    }

    /**
     * Stock adjustment as the service performs it: both stock columns changed and the history row (with the stock
     * after the change) inserted, committed in one transaction. {@code type} is ADD or WITHDRAW.
     */
    public long stockAdjustment(long bookId, String type, int copies, String reason) {
        int sign = switch (type) {
            case "ADD" -> 1;
            case "WITHDRAW" -> -1;
            default -> throw new IllegalArgumentException(type);
        };
        try (Connection c = connection()) {
            c.setAutoCommit(false);
            int total;
            int available;
            try (PreparedStatement ps = c.prepareStatement("UPDATE book SET total_copies = total_copies + ?, "
                    + "available_copies = available_copies + ? WHERE id = ? RETURNING total_copies, available_copies")) {
                ps.setInt(1, sign * copies);
                ps.setInt(2, sign * copies);
                ps.setLong(3, bookId);
                try (ResultSet rs = ps.executeQuery()) {
                    assertThat(rs.next()).as("fixture: book %d exists", bookId).isTrue();
                    total = rs.getInt(1);
                    available = rs.getInt(2);
                }
            }
            long id;
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO book_stock_adjustment (book_id, type, copies, "
                    + "reason, total_copies_after, available_copies_after) VALUES (?, ?, ?, ?, ?, ?) RETURNING id")) {
                ps.setLong(1, bookId);
                ps.setString(2, type);
                ps.setInt(3, copies);
                ps.setString(4, reason);
                ps.setInt(5, total);
                ps.setInt(6, available);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    id = rs.getLong(1);
                }
            }
            c.commit();
            return id;
        } catch (SQLException e) {
            throw new IllegalStateException("fixture stockAdjustment failed", e);
        }
    }

    /** ACTIVE loan, committed together with the matching stock decrement (one transaction). */
    public long activeLoan(long bookId, long memberId) {
        try (Connection c = connection()) {
            c.setAutoCommit(false);
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE book SET available_copies = available_copies - 1 WHERE id = ? AND available_copies > 0")) {
                ps.setLong(1, bookId);
                assertThat(ps.executeUpdate()).as("fixture: book %d has a copy to lend", bookId).isEqualTo(1);
            }
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO loan (book_id, member_id, status, borrow_date, due_date) "
                    + "VALUES (?, ?, 'ACTIVE', ?, ?) RETURNING id")) {
                ps.setLong(1, bookId);
                ps.setLong(2, memberId);
                ps.setDate(3, Date.valueOf(OLD_BORROW_DATE));
                ps.setDate(4, Date.valueOf(OLD_BORROW_DATE.plusDays(14)));
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    id = rs.getLong(1);
                }
            }
            c.commit();
            return id;
        } catch (SQLException e) {
            throw new IllegalStateException("fixture activeLoan failed", e);
        }
    }

    /** RETURNED loan (history only; does not touch stock). */
    public long returnedLoan(long bookId, long memberId) {
        return queryLong("INSERT INTO loan (book_id, member_id, status, borrow_date, due_date, return_date) "
                        + "VALUES (?, ?, 'RETURNED', ?, ?, ?) RETURNING id",
                bookId, memberId, Date.valueOf(OLD_BORROW_DATE), Date.valueOf(OLD_BORROW_DATE.plusDays(14)), Date.valueOf(OLD_BORROW_DATE.plusDays(7)));
    }

    // ------------------------------------------------------------------------------------------ reads (fresh tx)

    public record BookRow(long id, int totalCopies, int availableCopies) {
    }

    public record LoanRow(long id, long bookId, long memberId, String status,
                          LocalDate borrowDate, LocalDate returnDate) {
    }

    /** Every column the API can change (stock, metadata, archived flag); {@code authors}: names joined by ", ", by id. */
    public record BookState(long id, String title, String authors, String isbn, int totalCopies, int availableCopies,
                            boolean archived) {
    }

    public record MemberState(long id, String fullName, String email, boolean active) {
    }

    public record AdjustmentRow(long id, long bookId, String type, int copies, String reason, int totalCopiesAfter,
                                int availableCopiesAfter) {
    }

    /** Null when the book does not exist. */
    public BookState bookState(long id) {
        try (Connection c = connection();
             PreparedStatement ps = c.prepareStatement("""
                     SELECT b.id, b.title,
                            (SELECT string_agg(a.full_name, ', ' ORDER BY a.id)
                             FROM book_author ba JOIN author a ON a.id = ba.author_id
                             WHERE ba.book_id = b.id),
                            b.isbn, b.total_copies, b.available_copies, b.archived
                     FROM book b WHERE b.id = ?
                     """)) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new BookState(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getInt(5),
                        rs.getInt(6), rs.getBoolean(7));
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Null when the member does not exist. */
    public MemberState memberState(long id) {
        try (Connection c = connection();
             PreparedStatement ps = c.prepareStatement("SELECT id, full_name, email, active FROM member WHERE id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new MemberState(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getBoolean(4));
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The book's stock-adjustment history, oldest first. */
    public List<AdjustmentRow> adjustments(long bookId) {
        try (Connection c = connection();
             PreparedStatement ps = c.prepareStatement("SELECT id, book_id, type, copies, reason, total_copies_after, "
                     + "available_copies_after FROM book_stock_adjustment WHERE book_id = ? ORDER BY id")) {
            ps.setLong(1, bookId);
            List<AdjustmentRow> rows = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new AdjustmentRow(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getInt(4),
                            rs.getString(5), rs.getInt(6), rs.getInt(7)));
                }
            }
            return rows;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public BookRow bookRow(long id) {
        try (Connection c = connection();
             PreparedStatement ps = c.prepareStatement("SELECT id, total_copies, available_copies FROM book WHERE id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new BookRow(rs.getLong(1), rs.getInt(2), rs.getInt(3));
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public int availableCopies(long bookId) {
        BookRow row = bookRow(bookId);
        assertThat(row).as("book %d exists", bookId).isNotNull();
        return row.availableCopies();
    }

    public List<LoanRow> loans() {
        return loans("SELECT id, book_id, member_id, status, borrow_date, return_date FROM loan ORDER BY id");
    }

    public LoanRow loan(long id) {
        List<LoanRow> rows = loans("SELECT id, book_id, member_id, status, borrow_date, return_date "
                + "FROM loan WHERE id = " + id);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private List<LoanRow> loans(String sql) {
        try (Connection c = connection(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            List<LoanRow> rows = new ArrayList<>();
            while (rs.next()) {
                Date returned = rs.getDate(6);
                rows.add(new LoanRow(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getString(4),
                        rs.getDate(5).toLocalDate(), returned == null ? null : returned.toLocalDate()));
            }
            return rows;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public long countLoans() {
        return queryLong("SELECT count(*) FROM loan");
    }

    public long countActiveLoans(long memberId) {
        return queryLong("SELECT count(*) FROM loan WHERE member_id = ? AND status = 'ACTIVE'", memberId);
    }

    public long countRows(String table) {
        return queryLong("SELECT count(*) FROM " + table);
    }

    // ------------------------------------------------------------------------------------------ invariant oracle

    /**
     * The lending invariants, read from a fresh transaction:
     * <ol>
     *   <li>every book: available_copies = total_copies - count(ACTIVE loans of the book);</li>
     *   <li>no member has more than 3 ACTIVE loans;</li>
     *   <li>status = ACTIVE exactly when return_date is null;</li>
     *   <li>every book: 0 &lt;= available_copies &lt;= total_copies;</li>
     *   <li>the stock-adjustment history is a consistent chain: each entry's total_copies_after is the previous
     *       entry's plus/minus its copies, the newest entry's total_copies_after equals the book's total_copies (only
     *       adjustments change the total), and every entry has 0 &lt;= available after &lt;= total after;</li>
     *   <li>every book has at least one author (the database cannot enforce this; BookEntity.replaceAuthors does).</li>
     * </ol>
     */
    public void assertInvariants() {
        assertThat(queryStrings("""
                SELECT 'book ' || b.id || ': total=' || b.total_copies || ' available=' || b.available_copies
                       || ' active=' || count(l.id)
                FROM book b LEFT JOIN loan l ON l.book_id = b.id AND l.status = 'ACTIVE'
                GROUP BY b.id, b.total_copies, b.available_copies
                HAVING b.available_copies <> b.total_copies - count(l.id)
                """)).as("stock invariant: available = total - ACTIVE loans").isEmpty();
        assertThat(queryStrings("""
                SELECT 'member ' || member_id || ': active=' || count(*)
                FROM loan WHERE status = 'ACTIVE' GROUP BY member_id HAVING count(*) > 3
                """)).as("member limit invariant: at most 3 ACTIVE loans").isEmpty();
        assertThat(queryStrings("""
                SELECT 'loan ' || id || ': status=' || status || ' return_date=' || coalesce(return_date::text, 'null')
                FROM loan WHERE (status = 'ACTIVE') <> (return_date IS NULL)
                """)).as("ACTIVE <=> return_date IS NULL").isEmpty();
        assertThat(queryStrings("""
                SELECT 'book ' || id || ': total=' || total_copies || ' available=' || available_copies
                FROM book WHERE NOT (0 <= available_copies AND available_copies <= total_copies)
                """)).as("0 <= available <= total").isEmpty();
        assertThat(queryStrings("""
                SELECT 'adjustment ' || id || ' of book ' || book_id || ': ' || type || ' ' || copies
                       || ' total_after=' || total_copies_after || ' previous total_after=' || previous_total
                FROM (SELECT a.*, lag(total_copies_after) OVER (PARTITION BY book_id ORDER BY id) AS previous_total
                      FROM book_stock_adjustment a) chain
                WHERE previous_total IS NOT NULL
                  AND total_copies_after <> previous_total + CASE type WHEN 'ADD' THEN copies ELSE -copies END
                """)).as("stock-adjustment history is a consistent chain").isEmpty();
        assertThat(queryStrings("""
                SELECT 'book ' || b.id || ': total=' || b.total_copies || ' newest adjustment total_after='
                       || a.total_copies_after
                FROM book b
                JOIN LATERAL (SELECT total_copies_after FROM book_stock_adjustment
                              WHERE book_id = b.id ORDER BY id DESC LIMIT 1) a ON true
                WHERE a.total_copies_after <> b.total_copies
                """)).as("newest stock adjustment matches the book's total").isEmpty();
        assertThat(queryStrings("""
                SELECT 'adjustment ' || id || ': total_after=' || total_copies_after
                       || ' available_after=' || available_copies_after
                FROM book_stock_adjustment
                WHERE NOT (0 <= available_copies_after AND available_copies_after <= total_copies_after)
                """)).as("0 <= available after <= total after").isEmpty();
        assertThat(queryStrings("""
                SELECT 'book ' || b.id || ' has no author'
                FROM book b
                WHERE NOT EXISTS (SELECT 1 FROM book_author ba WHERE ba.book_id = b.id)
                """)).as("every book has at least one author").isEmpty();
    }

    // ------------------------------------------------------------------------------------------ low level

    public void execute(String sql) {
        try (Connection c = connection(); Statement st = c.createStatement()) {
            st.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException("SQL failed: " + sql, e);
        }
    }

    /** Executes a statement and returns the SQLException it raised (null when it succeeded). */
    public SQLException executeExpectingFailure(String sql, Object... params) {
        try (Connection c = connection(); PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, params);
            ps.execute();
            return null;
        } catch (SQLException e) {
            return e;
        }
    }

    /** Runs a statement on a connection the test controls, e.g. one that keeps a transaction open. */
    public static void execute(Connection connection, String sql, Object... params) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, params);
            statement.execute();
        }
    }

    /** Polls PostgreSQL until some session waits for a row lock (a request blocked by the test), at most 30 s. */
    public void waitUntilASessionWaitsForALock() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (queryLong("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'") == 0) {
            assertThat(System.nanoTime()).as("a request waits for the lock within 30 s").isLessThan(deadline);
            Thread.sleep(10);
        }
    }

    public long queryLong(String sql, Object... params) {
        try (Connection c = connection(); PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new IllegalStateException("No row: " + sql);
                }
                return rs.getLong(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("SQL failed: " + sql, e);
        }
    }

    public List<String> queryStrings(String sql, Object... params) {
        try (Connection c = connection(); PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, params);
            List<String> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException("SQL failed: " + sql, e);
        }
    }

    private static void bind(PreparedStatement ps, Object... params) throws SQLException {
        for (int i = 0; i < params.length; i++) {
            ps.setObject(i + 1, params[i]);
        }
    }
}
