package az.library.management.exceptions;

/** availableCopies is zero (409, "Kitab hal-hazırda mövcud deyil"). */
public class BookUnavailableException extends ApiException {

    public BookUnavailableException(long bookId) {
        super(ErrorCode.BOOK_UNAVAILABLE, bookId);
    }
}
