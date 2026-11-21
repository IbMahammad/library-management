package az.library.management.support;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Future;

import static org.awaitility.Awaitility.await;

/**
 * Deterministic race coordination without sleeps. A raw JDBC connection (outside the application's pool, autocommit
 * off) takes the contested row lock and keeps its transaction open. Workers are started, {@link #awaitWaiters} polls
 * {@code pg_stat_activity} until exactly N other backends of this database are waiting on a lock, and only then the
 * blocker commits or rolls back, releasing all waiters at once.
 */
public final class LockBlocker implements AutoCloseable {

    private static final Duration AWAIT_TIMEOUT = Duration.ofSeconds(60);

    private final TestDatabase database;
    private final Connection connection;
    private final int pid;

    public LockBlocker(TestDatabase database) {
        this.database = database;
        try {
            this.connection = database.newConnection();
            this.connection.setAutoCommit(false);
            try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery("SELECT pg_backend_pid()")) {
                rs.next();
                this.pid = rs.getInt(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** {@code SELECT ... FROM book WHERE id = ? FOR NO KEY UPDATE} (the lock every stock writer takes). */
    public LockBlocker lockBook(long bookId) {
        return lockRow("SELECT id FROM book WHERE id = ? FOR NO KEY UPDATE", bookId);
    }

    /** {@code SELECT ... FROM member WHERE id = ? FOR NO KEY UPDATE} (serialises every borrow of the member). */
    public LockBlocker lockMember(long memberId) {
        return lockRow("SELECT id FROM member WHERE id = ? FOR NO KEY UPDATE", memberId);
    }

    /** {@code SELECT ... FROM loan WHERE id = ? FOR NO KEY UPDATE} (serialises every return of the loan). */
    public LockBlocker lockLoan(long loanId) {
        return lockRow("SELECT id FROM loan WHERE id = ? FOR NO KEY UPDATE", loanId);
    }

    private LockBlocker lockRow(String sql, long id) {
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new IllegalStateException("blocker: no row for " + sql + " id=" + id);
                }
            }
            return this;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Runs a write inside the blocker's open transaction; returns the update count. */
    public int execute(String sql, Object... params) {
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            return ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("blocker SQL failed: " + sql, e);
        }
    }

    public int pid() {
        return pid;
    }

    /**
     * Number of backends waiting for a heavyweight lock BECAUSE OF this blocker, directly or transitively. Unrelated
     * lock waits in the database are not counted.
     *
     * <p>Why not {@code pg_locks.relation = 'book'::regclass}: the first waiter on a locked row waits on the blocker's
     * {@code transactionid} lock (relation NULL); only later waiters wait on the {@code tuple} lock (relation set),
     * and those are blocked by the first waiter, not by the blocker. The transitive closure over
     * {@code pg_blocking_pids()} captures exactly the queue behind this blocker.
     */
    public int waiters() {
        try (Connection poller = database.newConnection();
             PreparedStatement ps = poller.prepareStatement("""
                     WITH RECURSIVE waiting AS (
                         SELECT pid FROM pg_stat_activity
                         WHERE datname = current_database() AND wait_event_type = 'Lock'
                     ), blocked(pid) AS (
                         SELECT w.pid FROM waiting w WHERE ?::int = ANY (pg_blocking_pids(w.pid))
                         UNION
                         SELECT w.pid FROM waiting w JOIN blocked b ON b.pid = ANY (pg_blocking_pids(w.pid))
                     )
                     SELECT count(*) FROM blocked
                     """)) {
            ps.setInt(1, pid);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Polls until exactly {@code expected} backends are blocked. Fails immediately if any worker future has already
     * finished: in every blocker scenario each worker must be parked on the lock, so an early completion means the
     * request did not wait (wrong protocol) or failed.
     */
    public void awaitWaiters(int expected, List<? extends Future<?>> workers) {
        await("%d requests blocked on the lock held by pid %d".formatted(expected, pid))
                .atMost(AWAIT_TIMEOUT)
                .pollInterval(Duration.ofMillis(25))
                .until(() -> {
                    for (Future<?> worker : workers) {
                        if (worker.isDone()) {
                            throw new AssertionError("A worker finished while the blocker still held the lock: "
                                    + Workers.describe(worker));
                        }
                    }
                    return waiters() == expected;
                });
    }

    public void commit() {
        try {
            connection.commit();
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public void rollback() {
        try {
            connection.rollback();
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Rolls back anything still open and closes the connection (always call, e.g. try-with-resources). */
    @Override
    public void close() {
        try {
            if (!connection.isClosed()) {
                connection.rollback();
                connection.close();
            }
        } catch (SQLException ignored) {
            // best effort: closing the physical connection ends its transaction anyway
        }
    }
}
