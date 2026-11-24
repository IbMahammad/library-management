package az.library.management.model.response;

import io.swagger.v3.oas.annotations.media.Schema;

/** A successful login: send {@code Authorization: Bearer <accessToken>} with every further request. */
@Schema(name = "LoginResponse")
public record LoginResponseV1(
        @Schema(description = "Signed JWT (HS256)", requiredMode = Schema.RequiredMode.REQUIRED)
        String accessToken,
        @Schema(example = "Bearer", requiredMode = Schema.RequiredMode.REQUIRED)
        String tokenType,
        @Schema(description = "Seconds until the token expires", example = "3600", requiredMode = Schema.RequiredMode.REQUIRED)
        long expiresIn) {
}
