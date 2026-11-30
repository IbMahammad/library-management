package az.library.management.model.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Request body for {@code PUT /api/authors/{id}}: renames the author. Same rules as on creation; every book of the
 * author shows the new name.
 */
@Schema(name = "UpdateAuthorRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record AuthorUpdateRequest(
        @Schema(description = "Unique, case-insensitive", example = "İlyas Əfəndiyev", maxLength = 255,
                requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "{validation.notBlank}")
        @Size(max = 255, message = "{validation.size.max}")
        @Pattern(regexp = TextRules.SAFE_TEXT, message = "{validation.text.invalid}")
        String fullName) {
}
