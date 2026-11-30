package az.library.management.handler;

import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.model.response.ErrorResponse;
import az.library.management.model.response.ErrorResponse.FieldViolation;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;
import org.springframework.context.MessageSource;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.exc.UnrecognizedPropertyException;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Turns every exception into an {@link ErrorResponse} with a stable {@code code} and a localised {@code message}.
 * Bodies never contain exception messages, SQL, constraint names or stack traces.
 */
@Hidden
@Slf4j
@RestControllerAdvice
@RequiredArgsConstructor
public class GlobalExceptionHandler {

    private static final int MAX_ECHOED_FIELD_LENGTH = 100;

    /** Unique and foreign-key constraints whose violation is a business conflict (see the Liquibase changelogs). */
    private static final Map<String, ErrorCode> CONFLICT_CONSTRAINTS = Map.of(
            "uq_book_isbn", ErrorCode.BOOK_ISBN_ALREADY_EXISTS,
            "uq_member_email", ErrorCode.MEMBER_EMAIL_ALREADY_EXISTS,
            "fk_loan_book", ErrorCode.BOOK_HAS_HISTORY,
            "fk_book_stock_adjustment_book", ErrorCode.BOOK_HAS_HISTORY,
            "fk_loan_member", ErrorCode.MEMBER_HAS_HISTORY,
            "uq_author_full_name", ErrorCode.AUTHOR_ALREADY_EXISTS,
            "fk_book_author_author", ErrorCode.AUTHOR_HAS_BOOKS);

    private final MessageSource messageSource;
    private final Clock clock;

    // ------------------------------------------------------------------ business outcomes (404 / 409)
    // Thrown on purpose by services and entities; the ErrorCode already knows its status and message.

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ErrorResponse> handleApi(ApiException ex, HttpServletRequest request) {
        return errorResponse(ex.getErrorCode(), request, null);
    }

    // ------------------------------------------------------------------ invalid input (400)
    // The client sent something we cannot accept; the errors list names the fields so it can be fixed.

    /** {@code @Valid} request body. */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ErrorResponse> handleBodyValidation(MethodArgumentNotValidException ex, HttpServletRequest request) {
        List<FieldViolation> errors = new ArrayList<>();
        for (FieldError error : ex.getBindingResult().getFieldErrors()) {
            errors.add(new FieldViolation(error.getField(), error.getDefaultMessage()));
        }
        return errorResponse(ErrorCode.VALIDATION_FAILED, request, errors);
    }

    /** Constraints on path/query parameters (INVALID_PARAMETER), or on a body of such a method (VALIDATION_FAILED). */
    @ExceptionHandler(HandlerMethodValidationException.class)
    ResponseEntity<ErrorResponse> handleMethodValidation(HandlerMethodValidationException ex, HttpServletRequest request) {
        List<FieldViolation> errors = new ArrayList<>();
        boolean bodyFailed = false;
        for (var result : ex.getParameterValidationResults()) {
            var parameter = result.getMethodParameter();
            if (parameter.hasParameterAnnotation(RequestBody.class)) {
                bodyFailed = true;
            }
            String name = parameterName(parameter.getParameterAnnotation(PathVariable.class),
                    parameter.getParameterAnnotation(RequestParam.class), parameter.getParameterName());
            for (MessageSourceResolvable error : result.getResolvableErrors()) {
                String field = name;
                if (error instanceof FieldError fieldError) {
                    field = fieldError.getField();
                }
                errors.add(new FieldViolation(field, error.getDefaultMessage()));
            }
        }
        ErrorCode code = ErrorCode.INVALID_PARAMETER;
        if (bodyFailed) {
            code = ErrorCode.VALIDATION_FAILED;
        }
        return errorResponse(code, request, errors);
    }

    /** Malformed JSON, unknown or server-owned properties, values of the wrong type, missing body. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorResponse> handleNotReadable(HttpMessageNotReadableException ex, HttpServletRequest request) {
        List<FieldViolation> errors = null;
        JacksonException jackson = findCause(ex, JacksonException.class);
        String path = null;
        if (jackson != null) {
            path = jsonPath(jackson);
        }
        if (path != null) {
            String key = "validation.invalidValue";
            if (jackson instanceof UnrecognizedPropertyException) {
                key = "validation.unknownField";
            }
            errors = List.of(new FieldViolation(path, message(key, null)));
        }
        return errorResponse(ErrorCode.MALFORMED_REQUEST, request, errors);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ErrorResponse> handleTypeMismatch(MethodArgumentTypeMismatchException ex, HttpServletRequest request) {
        Class<?> type = ex.getRequiredType();
        String reason;
        if (type != null && type.isEnum()) {
            List<String> allowed = new ArrayList<>();
            for (Object constant : type.getEnumConstants()) {
                allowed.add(String.valueOf(constant));
            }
            reason = message("validation.allowedValues", new Object[]{String.join(", ", allowed)});
        } else if (type == Long.class || type == long.class) {
            reason = message("jakarta.validation.constraints.Positive.message", null);
        } else if (type == Integer.class || type == int.class) {
            reason = message("validation.integer", null);
        } else {
            reason = message("validation.invalidValue", null);
        }
        return errorResponse(ErrorCode.INVALID_PARAMETER, request, List.of(new FieldViolation(ex.getName(), reason)));
    }

    /** Other binding problems, e.g. a missing header. */
    @ExceptionHandler(ServletRequestBindingException.class)
    ResponseEntity<ErrorResponse> handleBinding(ServletRequestBindingException ex, HttpServletRequest request) {
        return errorResponse(ErrorCode.INVALID_PARAMETER, request, null);
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    ResponseEntity<ErrorResponse> handleMissingParameter(MissingServletRequestParameterException ex,
                                                           HttpServletRequest request) {
        return errorResponse(ErrorCode.INVALID_PARAMETER, request,
                List.of(new FieldViolation(ex.getParameterName(), message("jakarta.validation.constraints.NotNull.message", null))));
    }

    // ------------------------------------------------------------------ HTTP protocol errors (404 / 405 / 406 / 415)
    // Spring MVC throws these before a controller runs; they get the same JSON body as every other error.

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<ErrorResponse> handleNoResource(NoResourceFoundException ex, HttpServletRequest request) {
        return errorResponse(ErrorCode.RESOURCE_NOT_FOUND, request, null);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ErrorResponse> handleMethodNotAllowed(HttpRequestMethodNotSupportedException ex,
                                                           HttpServletRequest request) {
        HttpHeaders headers = new HttpHeaders();
        if (ex.getSupportedHttpMethods() != null) {
            headers.setAllow(ex.getSupportedHttpMethods());
        }
        return errorResponse(ErrorCode.METHOD_NOT_ALLOWED, request, null, headers);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ErrorResponse> handleUnsupportedMediaType(HttpMediaTypeNotSupportedException ex,
                                                               HttpServletRequest request) {
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(ex.getSupportedMediaTypes());
        return errorResponse(ErrorCode.UNSUPPORTED_MEDIA_TYPE, request, null, headers);
    }

    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    ResponseEntity<ErrorResponse> handleNotAcceptable(HttpMediaTypeNotAcceptableException ex, HttpServletRequest request) {
        return errorResponse(ErrorCode.NOT_ACCEPTABLE, request, null);
    }

    // ------------------------------------------------------------------ everything else: database or bug (409 / 503 / 500)
    // Unexpected exceptions: the database error code decides between conflict, "retry later" and a real bug.

    @ExceptionHandler(Exception.class)
    ResponseEntity<ErrorResponse> handleUnexpected(Exception ex, HttpServletRequest request) {
        // Other Spring MVC client errors (e.g. ResponseStatusException) keep their 4xx meaning.
        if (ex instanceof org.springframework.web.ErrorResponse spring && spring.getStatusCode().is4xxClientError()) {
            return errorResponse(clientErrorCode(spring.getStatusCode().value()), request, null);
        }
        ErrorCode code = classify(ex);
        if (code == ErrorCode.INTERNAL_ERROR) {
            log.error("Unhandled exception for {} {}", request.getMethod(), request.getRequestURI(), ex);
        } else {
            log.warn("{} for {} {}: {}", code, request.getMethod(), request.getRequestURI(), ex.toString());
        }
        HttpHeaders headers = new HttpHeaders();
        if (code == ErrorCode.CONCURRENCY_TIMEOUT) {
            headers.set(HttpHeaders.RETRY_AFTER, "1");
        }
        return errorResponse(code, request, null, headers);
    }

    /**
     * Maps a database failure by its SQLState, found anywhere in the cause chain (Spring wraps it differently depending
     * on where it was thrown).
     */
    static ErrorCode classify(Throwable ex) {
        SQLException sql = findCause(ex, SQLException.class);
        String state = "";
        if (sql != null && sql.getSQLState() != null) {
            state = sql.getSQLState();
        }
        // Deadlock or serialization failure: PostgreSQL rolled the transaction back, so retrying is safe.
        if (state.equals("40P01") || state.equals("40001")) {
            return ErrorCode.CONCURRENCY_TIMEOUT;
        }
        // Unique or foreign-key violation: a business conflict if the constraint is one we know.
        if (state.equals("23505") || state.equals("23503") || state.equals("23001")) {
            return conflictFor(constraintName(sql));
        }
        // Connection lost (SQLState class 08) or no connection available from the pool.
        if (state.startsWith("08") || findCause(ex, CannotCreateTransactionException.class) != null) {
            return ErrorCode.DATABASE_UNAVAILABLE;
        }
        return ErrorCode.INTERNAL_ERROR;
    }

    private static ErrorCode conflictFor(String constraint) {
        if (constraint == null) {
            return ErrorCode.INTERNAL_ERROR;
        }
        return CONFLICT_CONSTRAINTS.getOrDefault(constraint, ErrorCode.INTERNAL_ERROR);
    }

    /** Read from the server's structured error fields, so it does not depend on the server's message language. */
    private static String constraintName(SQLException sql) {
        if (sql instanceof PSQLException psql && psql.getServerErrorMessage() != null) {
            ServerErrorMessage message = psql.getServerErrorMessage();
            return message.getConstraint();
        }
        return null;
    }

    private static ErrorCode clientErrorCode(int status) {
        return switch (status) {
            case 404 -> ErrorCode.RESOURCE_NOT_FOUND;
            case 405 -> ErrorCode.METHOD_NOT_ALLOWED;
            case 406 -> ErrorCode.NOT_ACCEPTABLE;
            case 415 -> ErrorCode.UNSUPPORTED_MEDIA_TYPE;
            default -> ErrorCode.MALFORMED_REQUEST;
        };
    }

    // ------------------------------------------------------------------ building the body

    private ResponseEntity<ErrorResponse> errorResponse(ErrorCode code, HttpServletRequest request,
                                                        List<FieldViolation> errors) {
        return errorResponse(code, request, errors, new HttpHeaders());
    }

    private ResponseEntity<ErrorResponse> errorResponse(ErrorCode code, HttpServletRequest request,
                                                        List<FieldViolation> errors, HttpHeaders headers) {
        String text = message(code.messageKey(), null);
        if (text == null) {
            text = code.name();
        }
        if (errors != null) {
            errors = sortedByField(errors);
        }
        Instant now = Instant.now(clock).truncatedTo(ChronoUnit.MILLIS);
        ErrorResponse body = new ErrorResponse(code.status().value(), code.name(), text, request.getRequestURI(), now,
                errors);
        headers.set(HttpHeaders.CONTENT_LANGUAGE, LocaleContextHolder.getLocale().toLanguageTag());
        // A preset Content-Type skips content negotiation, so the body is written even for e.g. Accept: text/html.
        return ResponseEntity.status(code.status()).headers(headers).contentType(MediaType.APPLICATION_JSON).body(body);
    }

    /** Sorted by field, then message, so the order is the same on every request. */
    private static List<FieldViolation> sortedByField(List<FieldViolation> errors) {
        List<FieldViolation> sorted = new ArrayList<>(errors);
        sorted.sort(Comparator.comparing(FieldViolation::field, Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(FieldViolation::message, Comparator.nullsFirst(Comparator.naturalOrder())));
        return sorted;
    }

    /** Never throws: a missing key must not turn an error response into a second failure. */
    private String message(String key, Object[] args) {
        try {
            return messageSource.getMessage(key, args, LocaleContextHolder.getLocale());
        } catch (RuntimeException e) {
            log.warn("Could not resolve message '{}'", key, e);
            return null;
        }
    }

    private static String parameterName(PathVariable path, RequestParam param, String fallback) {
        if (path != null && !path.name().isEmpty()) {
            return path.name();
        }
        if (param != null && !param.name().isEmpty()) {
            return param.name();
        }
        return fallback;
    }

    /** JSON path such as {@code availableCopies} or {@code items[0].name}; null when Jackson has no location. */
    private static String jsonPath(JacksonException ex) {
        StringBuilder path = new StringBuilder();
        for (JacksonException.Reference ref : ex.getPath()) {
            if (ref.getPropertyName() != null) {
                if (!path.isEmpty()) {
                    path.append('.');
                }
                path.append(ref.getPropertyName());
            } else if (ref.getIndex() >= 0) {
                path.append('[').append(ref.getIndex()).append(']');
            }
        }
        if (path.isEmpty()) {
            return null;
        }
        // Client-supplied names are echoed back, so cap them.
        if (path.length() > MAX_ECHOED_FIELD_LENGTH) {
            return path.substring(0, MAX_ECHOED_FIELD_LENGTH) + "...";
        }
        return path.toString();
    }

    /** The first exception of {@code type} in the cause chain, or null. */
    private static <T extends Throwable> T findCause(Throwable ex, Class<T> type) {
        Throwable current = ex;
        while (current != null) {
            if (type.isInstance(current)) {
                return type.cast(current);
            }
            if (current.getCause() == current) {
                return null;
            }
            current = current.getCause();
        }
        return null;
    }
}
