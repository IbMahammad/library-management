package az.library.management.model.response;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;

/**
 * The JSON body of every error response.
 *
 * @param status    HTTP status, e.g. 409
 * @param code      stable machine-readable error code (ErrorCode), e.g. BOOK_UNAVAILABLE
 * @param message   localised text (Accept-Language: az by default, or en)
 * @param path      request path that failed
 * @param timestamp when it happened (UTC)
 * @param errors    field-level problems; only present when single fields or parameters can be named
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ErrorResponse(int status, String code, String message, String path, Instant timestamp,
                            List<FieldViolation> errors) {

    /** One rejected field or parameter. */
    public record FieldViolation(String field, String message) {
    }
}
