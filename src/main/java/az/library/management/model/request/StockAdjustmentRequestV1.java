package az.library.management.model.request;

import az.library.management.model.enums.StockAdjustmentType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Request body for {@code POST /api/v1/books/{id}/stock-adjustments}. */
@Schema(name = "StockAdjustmentRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record StockAdjustmentRequestV1(
        @Schema(description = "ADD puts new copies on the shelf; WITHDRAW takes copies that are on the shelf out of "
                + "the collection (borrowed copies cannot be withdrawn)", example = "WITHDRAW",
                requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull(message = "{validation.required}")
        StockAdjustmentType type,

        @Schema(description = "Number of copies", example = "1", minimum = "1", maximum = "10000",
                requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull(message = "{validation.required}")
        @Min(value = 1, message = "{validation.min}")
        @Max(value = 10_000, message = "{validation.max}")
        Integer copies,

        @Schema(description = "Why the stock changes; kept in the book's adjustment history", example = "Cildi zədələnib",
                maxLength = 500, requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "{validation.notBlank}")
        @Size(max = 500, message = "{validation.size.max}")
        @Pattern(regexp = TextRules.SAFE_TEXT, message = "{validation.text.invalid}")
        String reason) {
}
