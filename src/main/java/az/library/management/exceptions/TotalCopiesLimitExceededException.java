package az.library.management.exceptions;

/** Adding the copies would take the book above the total-copies limit (409). */
public class TotalCopiesLimitExceededException extends ApiException {

    public TotalCopiesLimitExceededException(long bookId) {
        super(ErrorCode.TOTAL_COPIES_LIMIT_EXCEEDED, bookId);
    }
}
