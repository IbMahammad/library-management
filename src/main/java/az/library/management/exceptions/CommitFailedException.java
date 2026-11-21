package az.library.management.exceptions;

import org.springframework.transaction.TransactionSystemException;

/**
 * Marks a failure raised while COMMIT was in progress. The database may or may not have applied the transaction
 * (e.g. the connection dropped after the server committed), so such a failure is never reported as "rolled back,
 * safe to retry": the exception handler maps it to 500 regardless of the SQLState in its cause chain.
 */
public class CommitFailedException extends TransactionSystemException {

    public CommitFailedException(Throwable cause) {
        super("Transaction commit failed; outcome may be unknown", cause);
    }
}
