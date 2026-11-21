package az.library.management.exceptions;

/**
 * Base of every business exception (one subclass per error, e.g. {@link BookUnavailableException}). It is the only
 * exception type that may produce a 4xx business response (404/409); the HTTP status and message key come from its
 * {@link ErrorCode}. Thrown deliberately by the service layer; infrastructure failures must never be wrapped in it.
 */
public class ApiException extends RuntimeException {

    private final ErrorCode errorCode;
    private final transient Object[] messageArgs;

    public ApiException(ErrorCode errorCode, Object... messageArgs) {
        super(errorCode.name());
        this.errorCode = errorCode;
        this.messageArgs = messageArgs == null ? new Object[0] : messageArgs.clone();
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }

    public Object[] getMessageArgs() {
        return messageArgs.clone();
    }
}
