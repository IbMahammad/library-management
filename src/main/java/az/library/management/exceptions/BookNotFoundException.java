package az.library.management.exceptions;

/** No book with the given id (404). */
public class BookNotFoundException extends ApiException {

    public BookNotFoundException(long bookId) {
        super(ErrorCode.BOOK_NOT_FOUND, bookId);
    }
}
