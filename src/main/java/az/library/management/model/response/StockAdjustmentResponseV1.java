package az.library.management.model.response;

import az.library.management.model.enums.StockAdjustmentType;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

/** One entry of a book's stock-adjustment history, with the book's stock right after it. */
@Schema(name = "StockAdjustment")
public record StockAdjustmentResponseV1(
        @Schema(example = "7", requiredMode = Schema.RequiredMode.REQUIRED)
        Long id,
        @Schema(example = "1", requiredMode = Schema.RequiredMode.REQUIRED)
        Long bookId,
        @Schema(example = "WITHDRAW", requiredMode = Schema.RequiredMode.REQUIRED)
        StockAdjustmentType type,
        @Schema(example = "1", requiredMode = Schema.RequiredMode.REQUIRED)
        int copies,
        @Schema(example = "Cildi zədələnib", requiredMode = Schema.RequiredMode.REQUIRED)
        String reason,
        @Schema(example = "4", requiredMode = Schema.RequiredMode.REQUIRED)
        int totalCopiesAfter,
        @Schema(example = "3", requiredMode = Schema.RequiredMode.REQUIRED)
        int availableCopiesAfter,
        @Schema(description = "UTC ISO-8601", example = "2026-11-22T08:30:00Z", requiredMode = Schema.RequiredMode.REQUIRED)
        Instant createdAt) {
}
