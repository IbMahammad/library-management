package az.library.management.model.response;

import az.library.management.exceptions.ErrorCode;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;

import org.springframework.http.HttpStatus;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * RFC 9457 problem document, served as {@code application/problem+json} for every error response of the API.
 *
 * <p>{@code type} is the URN {@code urn:library:error:<CODE>}. It identifies the problem type and is not meant to be
 * dereferenced. {@code code} carries the same value as a plain string so clients can branch on it without parsing
 * the URN. {@code detail} is localised from {@code Accept-Language}, with Azerbaijani as the default. {@code errors}
 * appears only when individual fields or parameters can be named.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(name = "Problem", description = "RFC 9457 problem details (application/problem+json)")
public record ErrorResponse(
        @Schema(description = "Problem type URN: urn:library:error:<code>", example = "urn:library:error:BOOK_UNAVAILABLE",
                requiredMode = Schema.RequiredMode.REQUIRED)
        String type,
        @Schema(description = "HTTP reason phrase for the status (not localised)", example = "Conflict",
                requiredMode = Schema.RequiredMode.REQUIRED)
        String title,
        @Schema(description = "HTTP status code", example = "409", requiredMode = Schema.RequiredMode.REQUIRED)
        int status,
        @Schema(description = "Localised, human-readable explanation (Accept-Language: az (default) or en)",
                example = "Kitab hal-hazırda mövcud deyil", requiredMode = Schema.RequiredMode.REQUIRED)
        String detail,
        @Schema(description = "Request path that produced the problem", example = "/api/v1/loans",
                requiredMode = Schema.RequiredMode.REQUIRED)
        String instance,
        @Schema(description = "Stable machine-readable error code", example = "BOOK_UNAVAILABLE",
                implementation = ErrorCode.class, requiredMode = Schema.RequiredMode.REQUIRED)
        String code,
        @Schema(description = "When the problem occurred (UTC, ISO-8601)", example = "2026-11-16T08:30:00Z",
                requiredMode = Schema.RequiredMode.REQUIRED)
        Instant timestamp,
        @ArraySchema(arraySchema = @Schema(description = "Field or parameter level problems, sorted by field. Present for "
                + "VALIDATION_FAILED, and for INVALID_PARAMETER / MALFORMED_REQUEST when a field can be named"))
        List<FieldViolation> errors) {

    @Schema(name = "FieldViolation", description = "One rejected field or parameter")
    public record FieldViolation(
            @Schema(description = "JSON property path, or path/query parameter name", example = "totalCopies")
            String field,
            @Schema(description = "Localised reason", example = "Ən azı 1 olmalıdır")
            String message) {
    }

    /** A problem body for {@code code}; {@code detail} falls back to the code when no message was found. */
    public static ErrorResponse of(ErrorCode code, String path, String detail, List<FieldViolation> errors) {
        HttpStatus status = code.status();
        return new ErrorResponse("urn:library:error:" + code.name(), status.getReasonPhrase(), status.value(),
                detail != null ? detail : code.name(), path, code.name(), Instant.now().truncatedTo(ChronoUnit.MILLIS),
                errors);
    }
}
