package az.library.management.model.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

/**
 * API-nin kitab haqqında qaytardığı cavab obyekti (DTO). Verilənlər bazası entity-si əvəzinə yalnız klientə lazım
 * olan sahələri daşıyır.
 */
@Schema(name = "Book")
public record BookResponseV1(
        @Schema(description = "Server-assigned id", example = "1", requiredMode = Schema.RequiredMode.REQUIRED)
        Long id,
        @Schema(example = "Əli və Nino", requiredMode = Schema.RequiredMode.REQUIRED)
        String title,
        @Schema(example = "Qurban Səid", requiredMode = Schema.RequiredMode.REQUIRED)
        String author,
        @Schema(description = "ISBN as sent (digits, hyphens, optional final X) or null", example = "978-9952-34-123-4",
                nullable = true)
        String isbn,
        @Schema(example = "5", requiredMode = Schema.RequiredMode.REQUIRED)
        int totalCopies,
        @Schema(description = "Copies currently on the shelf (server-owned)", example = "5",
                requiredMode = Schema.RequiredMode.REQUIRED)
        int availableCopies,
        @Schema(description = "Archived books cannot be borrowed (server-owned)", example = "false",
                requiredMode = Schema.RequiredMode.REQUIRED)
        boolean archived,
        @Schema(description = "Creation instant, UTC ISO-8601", example = "2026-11-16T08:30:00Z",
                requiredMode = Schema.RequiredMode.REQUIRED)
        Instant createdAt) {
}
