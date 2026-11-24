package az.library.management.service;

import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;

import java.sql.SQLException;
import java.util.Set;

/**
 * Identifies why the database rejected a write. Only the cases checked here are turned into business conflicts; every
 * other integrity violation stays an infrastructure error (500).
 */
final class ConstraintViolations {

    /** restrict_violation (FK ... ON DELETE RESTRICT) and foreign_key_violation (NO ACTION). */
    private static final Set<String> REFERENCED_ROW_STATES = Set.of("23001", "23503");

    private ConstraintViolations() {
    }

    /** True when the explicitly named constraint (e.g. a unique constraint) rejected the write. */
    static boolean isViolationOf(DataIntegrityViolationException exception, String constraintName) {
        for (Throwable t = exception; t != null; t = t.getCause()) {
            if (t instanceof ConstraintViolationException cve && constraintName.equalsIgnoreCase(cve.getConstraintName())) {
                return true;
            }
        }
        return false;
    }

    /**
     * True when a DELETE was rejected because other rows still reference the row (loan history, stock adjustments).
     * Decided by SQLState, not by constraint name: Hibernate does not report the name for {@code 23001}, and a DELETE
     * of a book or member can fail on a foreign key for no other reason.
     */
    static boolean isReferencedRowViolation(DataIntegrityViolationException exception) {
        for (Throwable t = exception; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && REFERENCED_ROW_STATES.contains(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }
}
