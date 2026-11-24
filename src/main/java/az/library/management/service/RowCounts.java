package az.library.management.service;

/** Checks the row count of a guarded UPDATE/DELETE: under the service's row locks it must change exactly one row. */
final class RowCounts {

    private RowCounts() {
    }

    /** Anything other than 1 means a broken invariant: the transaction rolls back and the client gets a 500. */
    static void requireExactlyOne(int changedRows, String operation) {
        if (changedRows != 1) {
            throw new IllegalStateException("Invariant violated: '" + operation + "' changed " + changedRows + " rows, expected 1");
        }
    }
}
