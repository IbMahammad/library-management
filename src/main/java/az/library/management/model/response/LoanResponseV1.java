package az.library.management.model.response;

import az.library.management.model.enums.LoanStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;

/**
 * API-nin borc (kitab götürmə) haqqında qaytardığı cavab obyekti (DTO): kitab, üzv, status və tarixlər.
 */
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
        @Schema(description = "Calendar date in the business time zone (Asia/Baku); null while ACTIVE",
                example = "2026-11-20", nullable = true)
        LocalDate returnDate) {
}
