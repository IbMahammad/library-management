package az.library.management.model.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Request body for {@code PUT /api/v1/books/{id}}: replaces the editable metadata. Stock, {@code archived} and the
 * other server-owned fields are not part of it (sending them is 400 MALFORMED_REQUEST). Same rules as on creation.
 */
@Schema(name = "UpdateBookRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE,
        description = "Replaces title, author and isbn. An omitted or null isbn removes it.")
public record BookUpdateRequestV1(
        @Schema(example = "Əli və Nino", maxLength = 255, requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "{validation.notBlank}")
        @Size(max = 255, message = "{validation.size.max}")
        @Pattern(regexp = TextRules.SAFE_TEXT, message = "{validation.text.invalid}")
        String title,

        @Schema(example = "Qurban Səid", maxLength = 255, requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "{validation.notBlank}")
        @Size(max = 255, message = "{validation.size.max}")
        @Pattern(regexp = TextRules.SAFE_TEXT, message = "{validation.text.invalid}")
        String author,

        @Schema(description = "ISBN-10/13: digits and hyphens, may end in X. Unique when present; null removes it.",
                example = "978-9952-34-123-4", maxLength = 17, pattern = BookCreateRequestV1.ISBN_PATTERN,
                requiredMode = Schema.RequiredMode.NOT_REQUIRED, nullable = true)
        @Size(max = 17, message = "{validation.size.max}")
        @Pattern(regexp = BookCreateRequestV1.ISBN_PATTERN, message = "{validation.isbn}")
        String isbn) {
}
