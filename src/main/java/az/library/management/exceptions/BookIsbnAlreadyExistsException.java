package az.library.management.exceptions;

/** Another book already uses this ISBN (409). */
public class BookIsbnAlreadyExistsException extends ApiException {

    public BookIsbnAlreadyExistsException(String isbn) {
        super(ErrorCode.BOOK_ISBN_ALREADY_EXISTS, isbn);
    }
}
