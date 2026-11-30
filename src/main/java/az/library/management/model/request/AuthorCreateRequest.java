package az.library.management.model.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Request body for {@code POST /api/authors}. {@code id} and {@code createdAt} are server-owned; unknown properties
 * are rejected with 400 MALFORMED_REQUEST. The name is unique case-insensitively (409 AUTHOR_ALREADY_EXISTS).
 */
@Schema(name = "CreateAuthorRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record AuthorCreateRequest(
        @Schema(description = "Unique, case-insensitive", example = "İlyas Əfəndiyev", maxLength = 255,
                requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank
        @Size(max = 255)
        String fullName) {
}
