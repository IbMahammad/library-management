package az.library.management.model.request;

import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.Set;

/**
 * Request body for {@code POST /api/books}. Server-owned fields ({@code id}, {@code availableCopies},
 * {@code createdAt}) are not part of this contract. Sending them, or any other unknown property, is rejected with
 * 400 MALFORMED_REQUEST.
 */
@Schema(name = "CreateBookRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE,
        description = "availableCopies starts equal to totalCopies")
public record BookCreateRequest(
        @Schema(example = "Əli və Nino", maxLength = 255,
                requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "{validation.notBlank}")
        @Size(max = 255, message = "{validation.size.max}")
        @Pattern(regexp = TextRules.SAFE_TEXT, message = "{validation.text.invalid}")
        String title,

        @ArraySchema(arraySchema = @Schema(description = "Ids of existing authors (GET /api/authors); duplicates are "
                + "ignored", example = "[1, 2]", requiredMode = Schema.RequiredMode.REQUIRED),
                schema = @Schema(example = "1", minimum = "1"), minItems = 1, maxItems = 10)
        @NotNull(message = "{validation.required}")
        @Size(min = 1, max = 10, message = "{validation.size.items}")
        Set<@NotNull(message = "{validation.required}") @Positive(message = "{validation.positive}") Long> authorIds,

        @Schema(description = "ISBN-10/13, unique when present",
                example = "978-9952-34-123-4", maxLength = 17, pattern = BookCreateRequest.ISBN_PATTERN,
                requiredMode = Schema.RequiredMode.NOT_REQUIRED, nullable = true)
        @Size(max = 17, message = "{validation.size.max}")
        @Pattern(regexp = BookCreateRequest.ISBN_PATTERN, message = "{validation.isbn}")
        String isbn,

        @Schema(example = "5", minimum = "1", maximum = "10000",
                requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull(message = "{validation.required}")
        @Min(value = 1, message = "{validation.min}")
        @Max(value = 10_000, message = "{validation.max}")
        Integer totalCopies) {

    /** 10-17 characters: starts with a digit, then digits or hyphens, ends with a digit or X. */
    public static final String ISBN_PATTERN = "^[0-9][0-9-]{8,15}[0-9X]$";
}
