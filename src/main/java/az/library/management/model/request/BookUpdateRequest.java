package az.library.management.model.request;

import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.Set;

/**
 * Request body for {@code PUT /api/books/{id}}: replaces the editable metadata (title, authors, isbn). Stock,
 * {@code archived} and the other server-owned fields are not part of it (sending them is 400 MALFORMED_REQUEST).
 * Same rules as on creation.
 */
@Schema(name = "UpdateBookRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record BookUpdateRequest(
        @Schema(example = "Əli və Nino", maxLength = 255, requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank
        @Size(max = 255)
        String title,

        @ArraySchema(arraySchema = @Schema(description = "Ids of existing authors (GET /api/authors); duplicates are "
                + "ignored", example = "[1, 2]", requiredMode = Schema.RequiredMode.REQUIRED),
                schema = @Schema(example = "1", minimum = "1"), minItems = 1, maxItems = 10)
        @NotNull
        @Size(min = 1, max = 10)
        Set<@NotNull @Positive Long> authorIds,

        @Schema(description = "ISBN-10/13, unique when present; null removes it",
                example = "978-9952-34-123-4", maxLength = 17, pattern = BookCreateRequest.ISBN_PATTERN,
                requiredMode = Schema.RequiredMode.NOT_REQUIRED, nullable = true)
        @Size(max = 17)
        @Pattern(regexp = BookCreateRequest.ISBN_PATTERN, message = "{validation.isbn}")
        String isbn) {
}
