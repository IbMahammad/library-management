package az.library.management.exceptions;

/** Fewer copies are on the shelf than the withdrawal asks for (409). */
public class NotEnoughAvailableCopiesException extends ApiException {

    public NotEnoughAvailableCopiesException(long bookId) {
        super(ErrorCode.NOT_ENOUGH_AVAILABLE_COPIES, bookId);
    }
}
