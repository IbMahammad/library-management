package az.library.management.service;

/** Guards against silently ignored update counts: every guarded write must affect exactly one row. */
final class RowCounts {

    private RowCounts() {
    }

    /**
     * Under the row locks the services take, a guarded UPDATE/DELETE always changes exactly one row; anything else means
     * a broken invariant, so the transaction is rolled back and the client gets a 500.
     */
    static void requireExactlyOne(int updatedRows, String operation) {
        if (updatedRows != 1) {
            throw new IllegalStateException("Invariant violated: '" + operation + "' updated " + updatedRows + " rows, expected 1");
        }
    }
}
