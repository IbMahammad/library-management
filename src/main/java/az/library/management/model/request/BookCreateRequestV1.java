package az.library.management.model.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Request body for {@code POST /api/v1/books}. Server-owned fields ({@code id}, {@code availableCopies},
 * {@code createdAt}) are not part of this contract. Sending them, or any other unknown property, is rejected with
 * 400 MALFORMED_REQUEST.
 */
@Schema(name = "CreateBookRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE,
        description = "New book. availableCopies is server-owned and starts equal to totalCopies.")
public record BookCreateRequestV1(
        @Schema(description = "Book title", example = "Əli və Nino", maxLength = 255,
                requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "{validation.notBlank}")
        @Size(max = 255, message = "{validation.size.max}")
        @Pattern(regexp = TextRules.SAFE_TEXT, message = "{validation.text.invalid}")
        String title,

        @Schema(description = "Author name", example = "Qurban Səid", maxLength = 255,
                requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "{validation.notBlank}")
        @Size(max = 255, message = "{validation.size.max}")
        @Pattern(regexp = TextRules.SAFE_TEXT, message = "{validation.text.invalid}")
        String author,

        @Schema(description = "Optional ISBN-10/13: digits and hyphens, may end in X. Unique when present.",
                example = "978-9952-34-123-4", maxLength = 17, pattern = BookCreateRequestV1.ISBN_PATTERN,
                requiredMode = Schema.RequiredMode.NOT_REQUIRED, nullable = true)
        @Size(max = 17, message = "{validation.size.max}")
        @Pattern(regexp = BookCreateRequestV1.ISBN_PATTERN, message = "{validation.isbn}")
        String isbn,

        @Schema(description = "Number of physical copies owned", example = "5", minimum = "1", maximum = "10000",
                requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull(message = "{validation.required}")
        @Min(value = 1, message = "{validation.min}")
        @Max(value = 10_000, message = "{validation.max}")
        Integer totalCopies) {

    /** 10-17 characters: starts with a digit, then digits or hyphens, ends with a digit or X. */
    public static final String ISBN_PATTERN = "^[0-9][0-9-]{8,15}[0-9X]$";
}
