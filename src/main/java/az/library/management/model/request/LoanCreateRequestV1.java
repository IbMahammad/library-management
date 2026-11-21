package az.library.management.model.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/**
 * Request body for {@code POST /api/v1/loans}. Status and dates are server-owned (borrowDate is today in the
 * business time zone); unknown properties are rejected with 400 MALFORMED_REQUEST.
 */
@Schema(name = "BorrowRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record LoanCreateRequestV1(
        @Schema(description = "Book to borrow", example = "1", minimum = "1", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull(message = "{validation.required}")
        @Positive(message = "{validation.positive}")
        Long bookId,

        @Schema(description = "Borrowing member", example = "1", minimum = "1", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull(message = "{validation.required}")
        @Positive(message = "{validation.positive}")
        Long memberId) {
}
