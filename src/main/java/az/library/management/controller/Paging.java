package az.library.management.controller;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

/** Paging rules shared by every list endpoint: page 0..MAX_PAGE, size 1..MAX_SIZE, always ordered by id ascending. */
final class Paging {

    /**
     * Bounds OFFSET scans (security review LOW-3): at most 100,000 * 100 rows are skipped, and page * size stays far
     * below Integer.MAX_VALUE, the limit of JPA's setFirstResult.
     */
    static final long MAX_PAGE = 100_000;
    static final long MAX_SIZE = 100;

    private Paging() {
    }

    static PageRequest byIdAscending(int page, int size) {
        return PageRequest.of(page, size, Sort.by(Sort.Direction.ASC, "id"));
    }
}
