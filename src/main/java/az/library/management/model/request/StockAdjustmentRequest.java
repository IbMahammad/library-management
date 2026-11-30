package az.library.management.model.request;

import az.library.management.model.entity.BookEntity;
import az.library.management.model.enums.StockAdjustmentType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Request body for {@code POST /api/books/{id}/stock-adjustments}. */
@Schema(name = "StockAdjustmentRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record StockAdjustmentRequest(
        @Schema(description = "WITHDRAW takes only copies that are on the shelf", example = "WITHDRAW",
                requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull
        StockAdjustmentType type,

        @Schema(example = "1",
                requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull
        @Min(value = 1)
        @Max(value = BookEntity.MAX_TOTAL_COPIES)
        Integer copies,

        @Schema(description = "Kept in the adjustment history", example = "Cildi zədələnib",
                maxLength = 500, requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank
        @Size(max = 500)
        String reason) {
}
