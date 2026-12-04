package az.library.management.exceptions;

import org.springframework.http.HttpStatus;

/**
 * Stable, client-facing error codes with their HTTP status. The code string is part of the API contract and must never
 * change; the localised text lives in messages*.properties under {@code error.<CODE>}.
 */
public enum ErrorCode {

    VALIDATION_FAILED(HttpStatus.BAD_REQUEST),
    MALFORMED_REQUEST(HttpStatus.BAD_REQUEST),
    INVALID_PARAMETER(HttpStatus.BAD_REQUEST),

    UNAUTHORIZED(HttpStatus.UNAUTHORIZED),
    FORBIDDEN(HttpStatus.FORBIDDEN),
    TOO_MANY_ATTEMPTS(HttpStatus.TOO_MANY_REQUESTS),

    BOOK_NOT_FOUND(HttpStatus.NOT_FOUND),
    MEMBER_NOT_FOUND(HttpStatus.NOT_FOUND),
    LOAN_NOT_FOUND(HttpStatus.NOT_FOUND),
    AUTHOR_NOT_FOUND(HttpStatus.NOT_FOUND),
    RESOURCE_NOT_FOUND(HttpStatus.NOT_FOUND),

    METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED),
    NOT_ACCEPTABLE(HttpStatus.NOT_ACCEPTABLE),
    UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE),

    BOOK_UNAVAILABLE(HttpStatus.CONFLICT),
    LOAN_LIMIT_REACHED(HttpStatus.CONFLICT),
    LOAN_ALREADY_RETURNED(HttpStatus.CONFLICT),
    BOOK_ALREADY_BORROWED(HttpStatus.CONFLICT),
    MEMBER_HAS_OVERDUE_LOANS(HttpStatus.CONFLICT),
    MEMBER_EMAIL_ALREADY_EXISTS(HttpStatus.CONFLICT),
    BOOK_ISBN_ALREADY_EXISTS(HttpStatus.CONFLICT),
    BOOK_ARCHIVED(HttpStatus.CONFLICT),
    MEMBER_INACTIVE(HttpStatus.CONFLICT),
    BOOK_HAS_HISTORY(HttpStatus.CONFLICT),
    MEMBER_HAS_HISTORY(HttpStatus.CONFLICT),
    NOT_ENOUGH_AVAILABLE_COPIES(HttpStatus.CONFLICT),
    TOTAL_COPIES_LIMIT_EXCEEDED(HttpStatus.CONFLICT),
    AUTHOR_HAS_BOOKS(HttpStatus.CONFLICT),
    AUTHOR_ALREADY_EXISTS(HttpStatus.CONFLICT),

    CONCURRENCY_TIMEOUT(HttpStatus.SERVICE_UNAVAILABLE),
    DATABASE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR);

    private final HttpStatus status;

    ErrorCode(HttpStatus status) {
        this.status = status;
    }

    public HttpStatus status() {
        return status;
    }

    public String messageKey() {
        return "error." + name();
    }
}
