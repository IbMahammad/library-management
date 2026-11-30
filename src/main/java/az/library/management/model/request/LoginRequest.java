package az.library.management.model.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Request body for {@code POST /api/auth/login}. */
@Schema(name = "LoginRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record LoginRequest(
        @Schema(description = "Case-insensitive", example = "librarian", maxLength = 50,
                requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank
        @Size(max = 50)
        String username,

        @Schema(example = "Librarian123!", maxLength = 72, format = "password", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank
        // BCrypt reads at most 72 bytes: this limits characters, AuthService also treats more than 72 bytes as a failed login.
        @Size(max = 72)
        String password) {

    /** Never print the password (e.g. in logs or exception messages). */
    @Override
    public String toString() {
        return "LoginRequest[username=" + username + ", password=***]";
    }
}
