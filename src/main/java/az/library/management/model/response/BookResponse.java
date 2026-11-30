package az.library.management.model.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;

/** A book as returned by the API. */
@Schema(name = "Book")
public record BookResponse(
        @Schema(example = "1", requiredMode = Schema.RequiredMode.REQUIRED)
        Long id,
        @Schema(example = "Əli və Nino", requiredMode = Schema.RequiredMode.REQUIRED)
        String title,
        @Schema(description = "At least one; ordered by id", requiredMode = Schema.RequiredMode.REQUIRED)
        List<BookAuthor> authors,
        @Schema(example = "978-9952-34-123-4", nullable = true)
        String isbn,
        @Schema(example = "5", requiredMode = Schema.RequiredMode.REQUIRED)
        int totalCopies,
        @Schema(description = "Copies on the shelf", example = "5",
                requiredMode = Schema.RequiredMode.REQUIRED)
        int availableCopies,
        @Schema(description = "Archived books cannot be borrowed", example = "false",
                requiredMode = Schema.RequiredMode.REQUIRED)
        boolean archived,
        @Schema(description = "UTC", example = "2026-11-16T08:30:00Z",
                requiredMode = Schema.RequiredMode.REQUIRED)
        Instant createdAt) {

    /** The short form of an author inside a book: enough to show the name and link to GET /authors/{id}. */
    @Schema(name = "BookAuthor")
    public record BookAuthor(
            @Schema(example = "1", requiredMode = Schema.RequiredMode.REQUIRED)
            Long id,
            @Schema(example = "Qurban Səid", requiredMode = Schema.RequiredMode.REQUIRED)
            String fullName) {
    }
}
