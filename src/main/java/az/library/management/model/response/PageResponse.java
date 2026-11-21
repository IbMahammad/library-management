package az.library.management.model.response;

import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.data.domain.Page;

import java.util.List;
import java.util.function.Function;

/** Stable pagination envelope (the JSON shape of Spring's {@code Page} is not a supported API contract). */
@Schema(description = "One page of results, ordered by id ascending")
public record PageResponse<T>(
        @Schema(description = "Items on this page", requiredMode = Schema.RequiredMode.REQUIRED)
        List<T> content,
        @Schema(description = "Zero-based page index", example = "0", requiredMode = Schema.RequiredMode.REQUIRED)
        int page,
        @Schema(description = "Requested page size (1-100)", example = "20", requiredMode = Schema.RequiredMode.REQUIRED)
        int size,
        @Schema(description = "Total matching items", example = "1", requiredMode = Schema.RequiredMode.REQUIRED)
        long totalElements,
        @Schema(description = "Total pages", example = "1", requiredMode = Schema.RequiredMode.REQUIRED)
        int totalPages) {

    public static <E, T> PageResponse<T> from(Page<E> page, Function<E, T> mapper) {
        return new PageResponse<>(page.getContent().stream().map(mapper).toList(),
                page.getNumber(), page.getSize(), page.getTotalElements(), page.getTotalPages());
    }
}
