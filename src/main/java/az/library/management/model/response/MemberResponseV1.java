package az.library.management.model.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

/**
 * API-nin üzv haqqında qaytardığı cavab obyekti (DTO).
 */
@Schema(name = "Member")
public record MemberResponseV1(
        @Schema(description = "Server-assigned id", example = "1", requiredMode = Schema.RequiredMode.REQUIRED)
        Long id,
        @Schema(example = "Aysel Məmmədova", requiredMode = Schema.RequiredMode.REQUIRED)
        String fullName,
        @Schema(description = "Stored lower-case", example = "aysel@example.az",
                requiredMode = Schema.RequiredMode.REQUIRED)
        String email,
        @Schema(description = "Inactive members cannot borrow (server-owned)", example = "true",
                requiredMode = Schema.RequiredMode.REQUIRED)
        boolean active,
        @Schema(description = "Creation instant, UTC ISO-8601", example = "2026-11-16T08:30:00Z",
                requiredMode = Schema.RequiredMode.REQUIRED)
        Instant createdAt) {
}
