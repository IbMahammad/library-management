package az.library.management.model.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Request body for {@code PUT /api/v1/members/{id}}: replaces the member's details. {@code active} and the other
 * server-owned fields are not part of it (sending them is 400 MALFORMED_REQUEST). Same rules as on registration.
 */
@Schema(name = "UpdateMemberRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record MemberUpdateRequestV1(
        @Schema(example = "Aysel Məmmədova", maxLength = 255, requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "{validation.notBlank}")
        @Size(max = 255, message = "{validation.size.max}")
        @Pattern(regexp = TextRules.SAFE_TEXT, message = "{validation.text.invalid}")
        String fullName,

        @Schema(description = "Email address, unique (case-insensitive)", example = "aysel@example.az",
                maxLength = 254, format = "email", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "{validation.notBlank}")
        @Size(max = 254, message = "{validation.size.max}")
        @Email(regexp = TextRules.ASCII_EMAIL, message = "{validation.email}")
        String email) {
}
