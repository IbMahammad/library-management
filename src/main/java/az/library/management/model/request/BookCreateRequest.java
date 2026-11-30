package az.library.management.model.request;

import az.library.management.model.entity.BookEntity;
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
        @NotBlank
        @Size(max = 255)
        String title,

        @ArraySchema(arraySchema = @Schema(description = "Ids of existing authors (GET /api/authors); duplicates are "
                + "ignored", example = "[1, 2]", requiredMode = Schema.RequiredMode.REQUIRED),
                schema = @Schema(example = "1", minimum = "1"), minItems = 1, maxItems = 10)
        @NotNull
        @Size(min = 1, max = 10)
        Set<@NotNull @Positive Long> authorIds,

        @Schema(description = "ISBN-10/13, unique when present",
                example = "978-9952-34-123-4", maxLength = 17, pattern = BookCreateRequest.ISBN_PATTERN,
                requiredMode = Schema.RequiredMode.NOT_REQUIRED, nullable = true)
        @Size(max = 17)
        @Pattern(regexp = BookCreateRequest.ISBN_PATTERN, message = "{validation.isbn}")
        String isbn,

        @Schema(example = "5",
                requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull
        @Min(value = 1)
        @Max(value = BookEntity.MAX_TOTAL_COPIES)
        Integer totalCopies) {

    /** 10-17 characters: starts with a digit, then digits or hyphens, ends with a digit or X. */
    public static final String ISBN_PATTERN = "^[0-9][0-9-]{8,15}[0-9X]$";
}
