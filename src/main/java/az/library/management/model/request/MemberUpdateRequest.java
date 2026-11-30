package az.library.management.model.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Request body for {@code PUT /api/members/{id}}: replaces the member's details. {@code active} and the other
 * server-owned fields are not part of it (sending them is 400 MALFORMED_REQUEST). Same rules as on registration.
 */
@Schema(name = "UpdateMemberRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record MemberUpdateRequest(
        @Schema(example = "Aysel Məmmədova", maxLength = 255, requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank
        @Size(max = 255)
        String fullName,

        @Schema(description = "Unique, case-insensitive", example = "aysel@example.az",
                maxLength = 254, format = "email", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank
        @Size(max = 254)
        @Email
        String email) {
}
