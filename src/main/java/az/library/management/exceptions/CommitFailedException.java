package az.library.management.exceptions;

import org.springframework.transaction.TransactionSystemException;

/**
 * Thrown when the physical COMMIT itself fails. The database may or may not have applied the transaction, so the API
 * answers 500 ("re-read before retrying") instead of a retryable 503, whatever the SQLState says.
 */
public class CommitFailedException extends TransactionSystemException {

    public CommitFailedException(Throwable cause) {
        super("Transaction commit failed; outcome may be unknown", cause);
    }
}
