package az.library.management.exceptions;

/** A book with loans or stock adjustments cannot be deleted; archive it instead (409). */
public class BookHasHistoryException extends ApiException {

    public BookHasHistoryException(long bookId) {
        super(ErrorCode.BOOK_HAS_HISTORY, bookId);
    }
}
