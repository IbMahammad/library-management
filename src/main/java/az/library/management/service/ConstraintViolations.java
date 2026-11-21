package az.library.management.service;

import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * Identifies which named database constraint rejected a write. Only violations of an explicitly named unique
 * constraint are turned into business conflicts; every other integrity violation stays an infrastructure error (500).
 */
final class ConstraintViolations {

    private ConstraintViolations() {
    }

    static boolean isViolationOf(DataIntegrityViolationException exception, String constraintName) {
        for (Throwable t = exception; t != null; t = t.getCause()) {
            if (t instanceof ConstraintViolationException cve && constraintName.equalsIgnoreCase(cve.getConstraintName())) {
                return true;
            }
        }
        return false;
    }
}
