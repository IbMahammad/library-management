package az.library.management.model.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Request body for {@code POST /api/v1/auth/login}. */
@Schema(name = "LoginRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record LoginRequestV1(
        @Schema(description = "Case-insensitive", example = "librarian", maxLength = 50,
                requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "{validation.notBlank}")
        @Size(max = 50, message = "{validation.size.max}")
        String username,

        @Schema(example = "Librarian123!", maxLength = 72, format = "password", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "{validation.notBlank}")
        // BCrypt only uses the first 72 bytes; longer input is rejected instead of silently truncated.
        @Size(max = 72, message = "{validation.size.max}")
        String password) {

    /** Never print the password (e.g. in logs or exception messages). */
    @Override
    public String toString() {
        return "LoginRequestV1[username=" + username + ", password=***]";
    }
}
