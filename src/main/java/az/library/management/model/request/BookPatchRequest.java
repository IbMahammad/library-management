package az.library.management.model.request;

import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.Set;

/**
 * Request body for {@code PATCH /api/books/{id}}: changes only the fields that are sent.
 * <ul>
 *     <li>A field that is missing or {@code null} is not changed. So PATCH cannot remove the ISBN; use PUT for that.</li>
 *     <li>A field that is sent must follow the same rules as in PUT: a title that is not blank, 1-10 ids of existing
 *     authors, a valid and unique ISBN.</li>
 *     <li>An empty body {@code {}} changes nothing.</li>
 * </ul>
 * Stock, {@code archived} and the other server-owned fields are not part of it (sending them is 400 MALFORMED_REQUEST).
 */
@Schema(name = "PatchBookRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record BookPatchRequest(
        @Schema(description = "Not blank when present", example = "Əli və Nino", maxLength = 255, nullable = true)
        @Size(max = 255)
        @Pattern(regexp = BookPatchRequest.NOT_BLANK_PATTERN, message = "{jakarta.validation.constraints.NotBlank.message}")
        String title,

        @ArraySchema(arraySchema = @Schema(description = "Ids of existing authors; replaces all authors when present, "
                + "duplicates are ignored", example = "[1, 2]", nullable = true),
                schema = @Schema(example = "1", minimum = "1"), minItems = 1, maxItems = 10)
        @Size(min = 1, max = 10)
        Set<@NotNull @Positive Long> authorIds,

        @Schema(description = "ISBN-10/13, unique; null or missing keeps the current ISBN",
                example = "978-9952-34-123-4", maxLength = 17, pattern = BookCreateRequest.ISBN_PATTERN, nullable = true)
        @Size(max = 17)
        @Pattern(regexp = BookCreateRequest.ISBN_PATTERN, message = "{validation.isbn}")
        String isbn) {

    /**
     * At least one character that is not whitespace. {@code @NotBlank} cannot be used, because it also rejects null.
     * {@code \p{javaWhitespace}} is {@link Character#isWhitespace}, the same rule as {@link String#isBlank()} that
     * {@code @NotBlank} uses, so a blank value is rejected exactly like in PUT. A null value is not checked.
     */
    public static final String NOT_BLANK_PATTERN = "(?s).*\\P{javaWhitespace}.*";
}
