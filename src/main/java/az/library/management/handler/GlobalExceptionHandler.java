package az.library.management.handler;

import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.model.response.ErrorResponse;
import az.library.management.model.response.ErrorResponse.FieldViolation;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.util.StringUtils;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.validation.method.ParameterErrors;
import org.springframework.validation.method.ParameterValidationResult;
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
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.exc.UnrecognizedPropertyException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Single translation point from exceptions to RFC 9457 {@code application/problem+json} responses.
 *
 * <p>Rules:
 * <ul>
 *   <li>Only {@link ApiException} (thrown deliberately by services) produces 404/409.</li>
 *   <li>Spring MVC input and protocol errors produce 400/404/405/406/415.</li>
 *   <li>Everything else goes through {@link InfrastructureFailureClassifier}: 503 for retryable database
 *       conditions, otherwise 500. An infrastructure exception can never produce 2xx or 409.</li>
 *   <li>Bodies never contain exception messages, class names, SQL, constraint names or stack traces. The
 *       {@code detail} is always a fixed, localised message.</li>
 * </ul>
 * Within one advice Spring picks the handler whose declared type is closest to the thrown type, so declaration order
 * does not matter. All infrastructure handling sits behind one {@code Exception} handler, so the outcome depends only
 * on the cause chain.
 */
@Hidden
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    static final String TYPE_PREFIX = "urn:library:error:";
    static final String RETRY_AFTER_SECONDS = "1";

    private final MessageSource messageSource;

    public GlobalExceptionHandler(MessageSource messageSource) {
        this.messageSource = messageSource;
    }

    // ---------------------------------------------------------------------------------------------- business

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ErrorResponse> handleLibrary(ApiException ex, HttpServletRequest request) {
        ErrorCode code = ex.getErrorCode();
        if (code.status().is5xxServerError()) {
            log.error("Service raised {} for {} {}", code, request.getMethod(), request.getRequestURI(), ex);
        } else {
            log.debug("Business outcome {} for {} {}", code, request.getMethod(), request.getRequestURI());
        }
        return problem(code, request, ex.getMessageArgs(), null);
    }

    // ---------------------------------------------------------------------------------------------- 400

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ErrorResponse> handleBodyValidation(MethodArgumentNotValidException ex, HttpServletRequest request) {
        List<FieldViolation> errors = new ArrayList<>();
        for (FieldError fe : ex.getBindingResult().getFieldErrors()) {
            errors.add(new FieldViolation(fe.getField(), messageOf(fe)));
        }
        for (ObjectError oe : ex.getBindingResult().getGlobalErrors()) {
            errors.add(new FieldViolation(oe.getObjectName(), messageOf(oe)));
        }
        return problem(ErrorCode.VALIDATION_FAILED, request, null, errors);
    }

    /**
     * Built-in method validation (constraints on {@code @PathVariable}/{@code @RequestParam}, or {@code @Valid} body
     * when the method also has parameter constraints). A violation on a path/query parameter is
     * {@code INVALID_PARAMETER}; a violation inside the request body is {@code VALIDATION_FAILED}.
     */
    @ExceptionHandler(HandlerMethodValidationException.class)
    ResponseEntity<ErrorResponse> handleMethodValidation(HandlerMethodValidationException ex, HttpServletRequest request) {
        List<FieldViolation> errors = new ArrayList<>();
        boolean bodyViolation = false;
        for (ParameterValidationResult result : ex.getParameterValidationResults()) {
            MethodParameter parameter = result.getMethodParameter();
            if (parameter.hasParameterAnnotation(RequestBody.class)) {
                bodyViolation = true;
            }
            if (result instanceof ParameterErrors parameterErrors) {
                for (FieldError fe : parameterErrors.getFieldErrors()) {
                    errors.add(new FieldViolation(fe.getField(), messageOf(fe)));
                }
                for (ObjectError oe : parameterErrors.getGlobalErrors()) {
                    errors.add(new FieldViolation(parameterName(parameter), messageOf(oe)));
                }
            } else {
                for (MessageSourceResolvable error : result.getResolvableErrors()) {
                    errors.add(new FieldViolation(parameterName(parameter), messageOf(error)));
                }
            }
        }
        for (MessageSourceResolvable error : ex.getCrossParameterValidationResults()) {
            errors.add(new FieldViolation(null, messageOf(error)));
        }
        return problem(bodyViolation ? ErrorCode.VALIDATION_FAILED : ErrorCode.INVALID_PARAMETER, request, null, errors);
    }

    /** Raised by {@code @Validated} beans (e.g. service-level method validation) outside MVC binding. */
    @ExceptionHandler(ConstraintViolationException.class)
    ResponseEntity<ErrorResponse> handleConstraintViolation(ConstraintViolationException ex, HttpServletRequest request) {
        List<FieldViolation> errors = ex.getConstraintViolations() == null ? List.of()
                : ex.getConstraintViolations().stream()
                .map(v -> new FieldViolation(leafName(v.getPropertyPath()), v.getMessage()))
                .toList();
        return problem(ErrorCode.VALIDATION_FAILED, request, null, errors);
    }

    /** Malformed JSON, unknown (including server-owned) properties, wrong value types, missing body. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorResponse> handleNotReadable(HttpMessageNotReadableException ex, HttpServletRequest request) {
        log.debug("Unreadable request body for {} {}: {}", request.getMethod(), request.getRequestURI(), ex.getMessage());
        List<FieldViolation> errors = null;
        JacksonException jackson = findCause(ex, JacksonException.class);
        if (jackson != null) {
            String path = jsonPath(jackson);
            if (path != null) {
                String key = jackson instanceof UnrecognizedPropertyException
                        ? "validation.unknownField" : "validation.invalidValue";
                errors = List.of(new FieldViolation(path, message(key, null)));
            }
        }
        return problem(ErrorCode.MALFORMED_REQUEST, request, null, errors);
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
        return problem(ErrorCode.INVALID_PARAMETER, request, null, List.of(new FieldViolation(ex.getName(), reason)));
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    ResponseEntity<ErrorResponse> handleMissingParameter(MissingServletRequestParameterException ex,
                                                           HttpServletRequest request) {
        return problem(ErrorCode.INVALID_PARAMETER, request, null,
                List.of(new FieldViolation(ex.getParameterName(), message("validation.required", null))));
    }

    /** Remaining binding problems: missing header, cookie, path variable after conversion, etc. */
    @ExceptionHandler(ServletRequestBindingException.class)
    ResponseEntity<ErrorResponse> handleBinding(ServletRequestBindingException ex, HttpServletRequest request) {
        return problem(ErrorCode.INVALID_PARAMETER, request, null, null);
    }

    // ---------------------------------------------------------------------------------------------- 404/405/406/415

    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    ResponseEntity<ErrorResponse> handleNoResource(Exception ex, HttpServletRequest request) {
        return problem(ErrorCode.RESOURCE_NOT_FOUND, request, null, null);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ErrorResponse> handleMethodNotAllowed(HttpRequestMethodNotSupportedException ex,
                                                           HttpServletRequest request) {
        HttpHeaders headers = new HttpHeaders();
        if (ex.getSupportedHttpMethods() != null) {
            headers.setAllow(ex.getSupportedHttpMethods());
        }
        return problem(ErrorCode.METHOD_NOT_ALLOWED, request, null, null, headers);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ErrorResponse> handleUnsupportedMediaType(HttpMediaTypeNotSupportedException ex,
                                                               HttpServletRequest request) {
        HttpHeaders headers = new HttpHeaders();
        if (!ex.getSupportedMediaTypes().isEmpty()) {
            headers.setAccept(ex.getSupportedMediaTypes());
        }
        return problem(ErrorCode.UNSUPPORTED_MEDIA_TYPE, request, null, null, headers);
    }

    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    ResponseEntity<ErrorResponse> handleNotAcceptable(HttpMediaTypeNotAcceptableException ex, HttpServletRequest request) {
        return problem(ErrorCode.NOT_ACCEPTABLE, request, null, null);
    }

    // ---------------------------------------------------------------------------------------------- 5xx

    /**
     * Every other exception: Spring DAO/transaction types, raw JPA/Hibernate/JDBC exceptions, commit failures,
     * invariant breaches ({@code IllegalStateException}), bugs. Retryable database conditions become 503,
     * everything else becomes 500.
     */
    @ExceptionHandler(Exception.class)
    ResponseEntity<ErrorResponse> handleUnexpected(Exception ex, HttpServletRequest request) {
        // Spring MVC client errors without a dedicated handler (ResponseStatusException, MissingServletRequestPart,
        // MaxUploadSizeExceeded, ...) keep their 4xx meaning instead of becoming a 500.
        if (ex instanceof org.springframework.web.ErrorResponse errorResponse && errorResponse.getStatusCode().is4xxClientError()) {
            log.debug("Client error {} for {} {}", errorResponse.getStatusCode(), request.getMethod(),
                    request.getRequestURI());
            return problem(clientErrorCode(errorResponse.getStatusCode().value()), request, null, null);
        }
        Optional<ErrorCode> infrastructure = InfrastructureFailureClassifier.classify(ex);
        if (infrastructure.isPresent()) {
            ErrorCode code = infrastructure.get();
            log.warn("{} for {} {}: {}", code, request.getMethod(), request.getRequestURI(), ex.toString(), ex);
            HttpHeaders headers = new HttpHeaders();
            if (code == ErrorCode.CONCURRENCY_TIMEOUT) {
                headers.set(HttpHeaders.RETRY_AFTER, RETRY_AFTER_SECONDS);
            }
            return problem(code, request, null, null, headers);
        }
        log.error("Unhandled exception for {} {}", request.getMethod(), request.getRequestURI(), ex);
        return problem(ErrorCode.INTERNAL_ERROR, request, null, null);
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

    // ---------------------------------------------------------------------------------------------- building

    private ResponseEntity<ErrorResponse> problem(ErrorCode code, HttpServletRequest request, Object[] args,
                                                    List<FieldViolation> errors) {
        return problem(code, request, args, errors, new HttpHeaders());
    }

    private ResponseEntity<ErrorResponse> problem(ErrorCode code, HttpServletRequest request, Object[] args,
                                                    List<FieldViolation> errors, HttpHeaders headers) {
        HttpStatus status = code.status();
        Locale locale = LocaleContextHolder.getLocale();
        List<FieldViolation> sorted = errors == null ? null : errors.stream()
                .sorted(Comparator.comparing(FieldViolation::field, Comparator.nullsFirst(Comparator.naturalOrder()))
                        .thenComparing(FieldViolation::message, Comparator.nullsFirst(Comparator.naturalOrder())))
                .toList();
        ErrorResponse body = new ErrorResponse(
                TYPE_PREFIX + code.name(),
                status.getReasonPhrase(),
                status.value(),
                detail(code, args),
                request.getRequestURI(),
                code.name(),
                Instant.now().truncatedTo(ChronoUnit.MILLIS),
                sorted);
        headers.set(HttpHeaders.CONTENT_LANGUAGE, locale.toLanguageTag());
        // A preset Content-Type bypasses content negotiation, so the problem body is written even when the client's
        // Accept header (e.g. text/html) does not match, instead of failing with a secondary 406.
        return ResponseEntity.status(status).headers(headers).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(body);
    }

    private String detail(ErrorCode code, Object[] args) {
        String text = message(code.messageKey(), args);
        if (text == null) {
            text = message(ErrorCode.INTERNAL_ERROR.messageKey(), null);
        }
        return text != null ? text : code.name();
    }

    /** Never throws: a missing key or a bad pattern must not turn an error response into a second failure. */
    private String message(String key, Object[] args) {
        try {
            return messageSource.getMessage(key, args, null, LocaleContextHolder.getLocale());
        } catch (RuntimeException e) {
            log.warn("Could not resolve message '{}'", key, e);
            return null;
        }
    }

    /** Violation messages are interpolated by the validator in the request locale (LocaleContextHolder). */
    private static String messageOf(MessageSourceResolvable error) {
        return error.getDefaultMessage();
    }

    private static String parameterName(MethodParameter parameter) {
        PathVariable pathVariable = parameter.getParameterAnnotation(PathVariable.class);
        if (pathVariable != null && StringUtils.hasText(pathVariable.name())) {
            return pathVariable.name();
        }
        RequestParam requestParam = parameter.getParameterAnnotation(RequestParam.class);
        if (requestParam != null && StringUtils.hasText(requestParam.name())) {
            return requestParam.name();
        }
        return parameter.getParameterName();
    }

    private static String leafName(Path path) {
        String name = null;
        if (path != null) {
            for (Path.Node node : path) {
                name = node.getName();
            }
        }
        return name;
    }

    /** JSON path such as {@code availableCopies} or {@code items[0].name}; null when Jackson has no location. */
    private static String jsonPath(JacksonException ex) {
        List<JacksonException.Reference> path = ex.getPath();
        if (path == null || path.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (JacksonException.Reference ref : path) {
            if (ref.getPropertyName() != null) {
                if (!sb.isEmpty()) {
                    sb.append('.');
                }
                sb.append(ref.getPropertyName());
            } else if (ref.getIndex() >= 0) {
                sb.append('[').append(ref.getIndex()).append(']');
            }
        }
        if (sb.isEmpty()) {
            return null;
        }
        // Client-supplied names are echoed back; cap them so a huge unknown property name is not amplified.
        return sb.length() > MAX_ECHOED_FIELD_LENGTH ? sb.substring(0, MAX_ECHOED_FIELD_LENGTH) + "..." : sb.toString();
    }

    private static final int MAX_ECHOED_FIELD_LENGTH = 100;

    private static <T extends Throwable> T findCause(Throwable ex, Class<T> type) {
        int depth = 0;
        for (Throwable t = ex; t != null && depth < 32; t = t.getCause(), depth++) {
            if (type.isInstance(t)) {
                return type.cast(t);
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return null;
    }
}
