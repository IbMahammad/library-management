package az.library.management.exceptions;

import org.springframework.http.HttpStatus;

/**
 * Stable, client-facing error codes. The {@code code} string is part of the public API contract and must never change
 * for an existing constant. Localised text lives in {@code messages*.properties} under {@code error.<CODE>}.
 */
public enum ErrorCode {

    // 400 — malformed input
    VALIDATION_FAILED(HttpStatus.BAD_REQUEST),
    MALFORMED_REQUEST(HttpStatus.BAD_REQUEST),
    INVALID_PARAMETER(HttpStatus.BAD_REQUEST),

    // 404 — missing resources
    BOOK_NOT_FOUND(HttpStatus.NOT_FOUND),
    MEMBER_NOT_FOUND(HttpStatus.NOT_FOUND),
    LOAN_NOT_FOUND(HttpStatus.NOT_FOUND),
    RESOURCE_NOT_FOUND(HttpStatus.NOT_FOUND),

    // 405 / 406 / 415 — protocol misuse
    METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED),
    NOT_ACCEPTABLE(HttpStatus.NOT_ACCEPTABLE),
    UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE),

    // 409 — documented business conflicts
    BOOK_UNAVAILABLE(HttpStatus.CONFLICT),
    LOAN_LIMIT_REACHED(HttpStatus.CONFLICT),
    LOAN_ALREADY_RETURNED(HttpStatus.CONFLICT),
    MEMBER_EMAIL_ALREADY_EXISTS(HttpStatus.CONFLICT),
    BOOK_ISBN_ALREADY_EXISTS(HttpStatus.CONFLICT),
    BOOK_ARCHIVED(HttpStatus.CONFLICT),
    MEMBER_INACTIVE(HttpStatus.CONFLICT),
    BOOK_HAS_HISTORY(HttpStatus.CONFLICT),
    MEMBER_HAS_HISTORY(HttpStatus.CONFLICT),
    NOT_ENOUGH_AVAILABLE_COPIES(HttpStatus.CONFLICT),
    TOTAL_COPIES_LIMIT_EXCEEDED(HttpStatus.CONFLICT),

    // 5xx — infrastructure (never reported as a business conflict)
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
