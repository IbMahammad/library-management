package az.library.management.model.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Request body for {@code PATCH /api/members/{id}}: changes only the fields that are sent.
 * <ul>
 *     <li>A field that is missing or {@code null} is not changed.</li>
 *     <li>A field that is sent must follow the same rules as in PUT: a name that is not blank, a valid e-mail that no
 *     other member has (case-insensitive).</li>
 *     <li>An empty body {@code {}} changes nothing.</li>
 * </ul>
 * {@code active} and the other server-owned fields are not part of it (sending them is 400 MALFORMED_REQUEST).
 */
@Schema(name = "PatchMemberRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record MemberPatchRequest(
        @Schema(description = "Not blank when present", example = "Aysel Məmmədova", maxLength = 255, nullable = true)
        @Size(max = 255)
        @Pattern(regexp = BookPatchRequest.NOT_BLANK_PATTERN, message = "{jakarta.validation.constraints.NotBlank.message}")
        String fullName,

        @Schema(description = "Unique, case-insensitive", example = "aysel@example.az", maxLength = 254,
                format = "email", nullable = true)
        @Size(max = 254)
        @Email
        @Pattern(regexp = BookPatchRequest.NOT_BLANK_PATTERN, message = "{jakarta.validation.constraints.NotBlank.message}")
        String email) {
}
