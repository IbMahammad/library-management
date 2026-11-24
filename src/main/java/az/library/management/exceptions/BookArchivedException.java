package az.library.management.exceptions;

/** An archived book cannot be borrowed (409). */
public class BookArchivedException extends ApiException {

    public BookArchivedException(long bookId) {
        super(ErrorCode.BOOK_ARCHIVED, bookId);
    }
}
