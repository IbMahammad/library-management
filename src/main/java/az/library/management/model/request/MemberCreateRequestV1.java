package az.library.management.model.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Request body for {@code POST /api/v1/members}. {@code id} and {@code createdAt} are server-owned; unknown
 * properties are rejected with 400 MALFORMED_REQUEST. Email uniqueness is case-insensitive.
 */
@Schema(name = "CreateMemberRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record MemberCreateRequestV1(
        @Schema(description = "Full name of the member", example = "Aysel Məmmədova", maxLength = 255,
                requiredMode = Schema.RequiredMode.REQUIRED)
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
