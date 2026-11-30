package az.library.management.model.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

/** An author as returned by the API. */
@Schema(name = "Author")
public record AuthorResponse(
        @Schema(example = "1", requiredMode = Schema.RequiredMode.REQUIRED)
        Long id,
        @Schema(description = "As entered (only surrounding spaces removed)", example = "İlyas Əfəndiyev",
                requiredMode = Schema.RequiredMode.REQUIRED)
        String fullName,
        @Schema(description = "UTC", example = "2026-11-16T08:30:00Z",
                requiredMode = Schema.RequiredMode.REQUIRED)
        Instant createdAt) {
}
