package az.library.management.model.response;

import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.util.List;
import java.util.function.Function;

/** Stable pagination envelope (the JSON shape of Spring's {@code Page} is not a supported API contract). */
@Schema(description = "One page of results, ordered by id ascending")
public record PageResponse<T>(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
        List<T> content,
        @Schema(description = "Zero-based page index", example = "0", requiredMode = Schema.RequiredMode.REQUIRED)
        int page,
        @Schema(description = "Requested page size (1-100)", example = "20", requiredMode = Schema.RequiredMode.REQUIRED)
        int size,
        @Schema(example = "1", requiredMode = Schema.RequiredMode.REQUIRED)
        long totalElements,
        @Schema(example = "1", requiredMode = Schema.RequiredMode.REQUIRED)
        int totalPages) {

    /** Pages after this one are always empty; the cap keeps the row offset (page * size) inside an int. */
    public static final int MAX_PAGE = 100_000;

    /**
     * The paging rule of every list endpoint: results ordered by id ascending (a {@code sort} sent by the client is
     * ignored) and the page number capped at {@link #MAX_PAGE}. The size is already limited to 100 by
     * {@code spring.data.web.pageable.max-page-size}.
     */
    public static Pageable orderedById(Pageable requested) {
        int page = Math.min(requested.getPageNumber(), MAX_PAGE);
        return PageRequest.of(page, requested.getPageSize(), Sort.by("id"));
    }

    public static <E, T> PageResponse<T> from(Page<E> page, Function<E, T> mapper) {
        return new PageResponse<>(page.getContent().stream().map(mapper).toList(),
                page.getNumber(), page.getSize(), page.getTotalElements(), page.getTotalPages());
    }
}
