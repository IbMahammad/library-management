package az.library.management.model.response;

import az.library.management.model.enums.LoanStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;

/** A loan as returned by the API. */
@Schema(name = "Loan")
public record LoanResponseV1(
        @Schema(description = "Server-assigned id", example = "10", requiredMode = Schema.RequiredMode.REQUIRED)
        Long id,
        @Schema(example = "1", requiredMode = Schema.RequiredMode.REQUIRED)
        Long bookId,
        @Schema(example = "1", requiredMode = Schema.RequiredMode.REQUIRED)
        Long memberId,
        @Schema(description = "ACTIVE until returned", example = "ACTIVE", requiredMode = Schema.RequiredMode.REQUIRED)
        LoanStatus status,
        @Schema(description = "Calendar date in the business time zone (Asia/Baku)", example = "2026-11-16",
                requiredMode = Schema.RequiredMode.REQUIRED)
        LocalDate borrowDate,
        @Schema(description = "borrowDate + 14 days", example = "2026-11-30", requiredMode = Schema.RequiredMode.REQUIRED)
        LocalDate dueDate,
        @Schema(description = "Calendar date in the business time zone (Asia/Baku); null while ACTIVE",
                example = "2026-11-20", nullable = true)
        LocalDate returnDate,
        @Schema(description = "ACTIVE and today (Asia/Baku) is after dueDate (computed, not stored)", example = "false",
                requiredMode = Schema.RequiredMode.REQUIRED)
        boolean overdue) {
}
