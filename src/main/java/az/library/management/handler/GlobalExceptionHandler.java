package az.library.management.handler;

import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.CommitFailedException;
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Turns every exception into an RFC 9457 {@code application/problem+json} body with a stable {@code code} and a
 * localised {@code detail}. Bodies never contain exception messages, SQL, constraint names or stack traces.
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

    // ------------------------------------------------------------------ business outcomes (404 / 409)

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ErrorResponse> handleApi(ApiException ex, HttpServletRequest request) {
        return problem(ex.getErrorCode(), request, null);
    }

    // ------------------------------------------------------------------ invalid input (400)

    /** {@code @Valid} request body. */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ErrorResponse> handleBodyValidation(MethodArgumentNotValidException ex, HttpServletRequest request) {
        List<FieldViolation> errors = new ArrayList<>();
        for (FieldError error : ex.getBindingResult().getFieldErrors()) {
            errors.add(new FieldViolation(error.getField(), error.getDefaultMessage()));
        }
        return problem(ErrorCode.VALIDATION_FAILED, request, errors);
    }

    /** Constraints on path/query parameters (INVALID_PARAMETER), or on a body of such a method (VALIDATION_FAILED). */
    @ExceptionHandler(HandlerMethodValidationException.class)
    ResponseEntity<ErrorResponse> handleMethodValidation(HandlerMethodValidationException ex, HttpServletRequest request) {
        List<FieldViolation> errors = new ArrayList<>();
        boolean body = false;
        for (var result : ex.getParameterValidationResults()) {
            var parameter = result.getMethodParameter();
            body |= parameter.hasParameterAnnotation(RequestBody.class);
            String name = parameterName(parameter.getParameterAnnotation(PathVariable.class),
                    parameter.getParameterAnnotation(RequestParam.class), parameter.getParameterName());
            for (MessageSourceResolvable error : result.getResolvableErrors()) {
                String field = error instanceof FieldError fieldError ? fieldError.getField() : name;
                errors.add(new FieldViolation(field, error.getDefaultMessage()));
            }
        }
        return problem(body ? ErrorCode.VALIDATION_FAILED : ErrorCode.INVALID_PARAMETER, request, errors);
    }

    /** Malformed JSON, unknown or server-owned properties, values of the wrong type, missing body. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorResponse> handleNotReadable(HttpMessageNotReadableException ex, HttpServletRequest request) {
        List<FieldViolation> errors = null;
        JacksonException jackson = findCause(ex, JacksonException.class);
        String path = jackson == null ? null : jsonPath(jackson);
        if (path != null) {
            String key = jackson instanceof UnrecognizedPropertyException ? "validation.unknownField" : "validation.invalidValue";
            errors = List.of(new FieldViolation(path, message(key, null)));
        }
        return problem(ErrorCode.MALFORMED_REQUEST, request, errors);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ErrorResponse> handleTypeMismatch(MethodArgumentTypeMismatchException ex, HttpServletRequest request) {
        Class<?> type = ex.getRequiredType();
        String reason;
        if (type != null && type.isEnum()) {
            String allowed = Arrays.stream(type.getEnumConstants()).map(String::valueOf).collect(Collectors.joining(", "));
            reason = message("validation.allowedValues", new Object[]{allowed});
        } else if (type == Long.class || type == long.class) {
            reason = message("validation.positive", null);
        } else if (type == Integer.class || type == int.class) {
            reason = message("validation.integer", null);
        } else {
            reason = message("validation.invalidValue", null);
        }
        return problem(ErrorCode.INVALID_PARAMETER, request, List.of(new FieldViolation(ex.getName(), reason)));
    }

    /** Other binding problems, e.g. a missing header. */
    @ExceptionHandler(ServletRequestBindingException.class)
    ResponseEntity<ErrorResponse> handleBinding(ServletRequestBindingException ex, HttpServletRequest request) {
        return problem(ErrorCode.INVALID_PARAMETER, request, null);
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    ResponseEntity<ErrorResponse> handleMissingParameter(MissingServletRequestParameterException ex,
                                                           HttpServletRequest request) {
        return problem(ErrorCode.INVALID_PARAMETER, request,
                List.of(new FieldViolation(ex.getParameterName(), message("validation.required", null))));
    }

    // ------------------------------------------------------------------ HTTP protocol errors (404 / 405 / 406 / 415)

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<ErrorResponse> handleNoResource(NoResourceFoundException ex, HttpServletRequest request) {
        return problem(ErrorCode.RESOURCE_NOT_FOUND, request, null);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ErrorResponse> handleMethodNotAllowed(HttpRequestMethodNotSupportedException ex,
                                                           HttpServletRequest request) {
        HttpHeaders headers = new HttpHeaders();
        if (ex.getSupportedHttpMethods() != null) {
            headers.setAllow(ex.getSupportedHttpMethods());
        }
        return problem(ErrorCode.METHOD_NOT_ALLOWED, request, null, headers);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ErrorResponse> handleUnsupportedMediaType(HttpMediaTypeNotSupportedException ex,
                                                               HttpServletRequest request) {
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(ex.getSupportedMediaTypes());
        return problem(ErrorCode.UNSUPPORTED_MEDIA_TYPE, request, null, headers);
    }

    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    ResponseEntity<ErrorResponse> handleNotAcceptable(HttpMediaTypeNotAcceptableException ex, HttpServletRequest request) {
        return problem(ErrorCode.NOT_ACCEPTABLE, request, null);
    }

    // ------------------------------------------------------------------ everything else: database or bug (409 / 503 / 500)

    @ExceptionHandler(Exception.class)
    ResponseEntity<ErrorResponse> handleUnexpected(Exception ex, HttpServletRequest request) {
        // Other Spring MVC client errors (e.g. ResponseStatusException) keep their 4xx meaning.
        if (ex instanceof org.springframework.web.ErrorResponse spring && spring.getStatusCode().is4xxClientError()) {
            return problem(clientErrorCode(spring.getStatusCode().value()), request, null);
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
        return problem(code, request, null, headers);
    }

    /**
     * Maps a database failure by its SQLState, found anywhere in the cause chain (Spring wraps it differently depending
     * on where it was thrown).
     */
    static ErrorCode classify(Throwable ex) {
        // The outcome of a failed COMMIT is unknown, so it is never reported as "rolled back, retry" (503).
        if (findCause(ex, CommitFailedException.class) != null) {
            return ErrorCode.INTERNAL_ERROR;
        }
        SQLException sql = findCause(ex, SQLException.class);
        String state = sql == null || sql.getSQLState() == null ? "" : sql.getSQLState();
        return switch (state) {
            // lock_timeout, statement_timeout, deadlock, serialization failure: rolled back, safe to retry
            case "55P03", "57014", "40P01", "40001" -> ErrorCode.CONCURRENCY_TIMEOUT;
            // unique / foreign-key violation: a business conflict if the constraint is one we know
            case "23505", "23503", "23001" -> conflictFor(constraintName(sql));
            default -> state.startsWith("08") || findCause(ex, CannotCreateTransactionException.class) != null
                    ? ErrorCode.DATABASE_UNAVAILABLE   // connection lost or pool exhausted
                    : ErrorCode.INTERNAL_ERROR;
        };
    }

    private static ErrorCode conflictFor(String constraint) {
        return constraint == null ? ErrorCode.INTERNAL_ERROR
                : CONFLICT_CONSTRAINTS.getOrDefault(constraint, ErrorCode.INTERNAL_ERROR);
    }

    /** Read from the server's structured error fields, so it does not depend on the server's message language. */
    private static String constraintName(SQLException sql) {
        if (sql instanceof PSQLException psql) {
            ServerErrorMessage message = psql.getServerErrorMessage();
            return message == null ? null : message.getConstraint();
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

    private ResponseEntity<ErrorResponse> problem(ErrorCode code, HttpServletRequest request, List<FieldViolation> errors) {
        return problem(code, request, errors, new HttpHeaders());
    }

    private ResponseEntity<ErrorResponse> problem(ErrorCode code, HttpServletRequest request, List<FieldViolation> errors,
                                                    HttpHeaders headers) {
        ErrorResponse body = ErrorResponse.of(code, request.getRequestURI(), message(code.messageKey(), null), sorted(errors));
        headers.set(HttpHeaders.CONTENT_LANGUAGE, LocaleContextHolder.getLocale().toLanguageTag());
        // A preset Content-Type skips content negotiation, so the body is written even for e.g. Accept: text/html.
        return ResponseEntity.status(code.status()).headers(headers).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(body);
    }

    private static List<FieldViolation> sorted(List<FieldViolation> errors) {
        return errors == null ? null : errors.stream()
                .sorted(Comparator.comparing(FieldViolation::field, Comparator.nullsFirst(Comparator.naturalOrder()))
                        .thenComparing(FieldViolation::message, Comparator.nullsFirst(Comparator.naturalOrder())))
                .toList();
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
                path.append(path.isEmpty() ? "" : ".").append(ref.getPropertyName());
            } else if (ref.getIndex() >= 0) {
                path.append('[').append(ref.getIndex()).append(']');
            }
        }
        if (path.isEmpty()) {
            return null;
        }
        // Client-supplied names are echoed back, so cap them.
        return path.length() > MAX_ECHOED_FIELD_LENGTH ? path.substring(0, MAX_ECHOED_FIELD_LENGTH) + "..." : path.toString();
    }

    private static <T extends Throwable> T findCause(Throwable ex, Class<T> type) {
        for (Throwable t = ex; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (type.isInstance(t)) {
                return type.cast(t);
            }
        }
        return null;
    }
}
