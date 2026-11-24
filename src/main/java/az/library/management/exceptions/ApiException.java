package az.library.management.exceptions;

import lombok.Getter;

/**
 * A business outcome the service layer reports on purpose, such as "book not found" or "loan limit reached".
 * The {@link ErrorCode} decides the HTTP status and the localised message; GlobalExceptionHandler turns it into the
 * error body.
 */
@Getter
public class ApiException extends RuntimeException {

    private final ErrorCode errorCode;

    public ApiException(ErrorCode errorCode) {
        super(errorCode.name());
        this.errorCode = errorCode;
    }
}
