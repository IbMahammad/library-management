package az.library.management.performance;

import az.library.management.model.enums.UserRole;
import az.library.management.model.response.BookResponse;
import az.library.management.model.response.PageResponse;
import az.library.management.security.CurrentUser;
import az.library.management.service.BookService;
import az.library.management.support.AbstractAcceptanceIT;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Guards the rewritten BookRepository.search on real PostgreSQL: the author match is now an id subquery instead of a
 * join with DISTINCT. The results must be exactly the same as before: each book once, correct totals and full pages,
 * and the archived rules for MEMBER and LIBRARIAN.
 */
class BookSearchIT extends AbstractAcceptanceIT {

    private static final CurrentUser LIBRARIAN = new CurrentUser("librarian", UserRole.LIBRARIAN, null);

    @Autowired
    private BookService bookService;

    private List<Long> ids(PageResponse<BookResponse> page) {
        return page.content().stream().map(BookResponse::id).toList();
    }

    private PageResponse<BookResponse> search(String query, Boolean archived, CurrentUser user) {
        return bookService.search(query, archived, user, PageRequest.of(0, 20));
    }

    @Test
    void aMemberNeverGetsAnArchivedBookWhetherTitleIsbnOrAuthorMatches() {
        long archivedByTitle = db.book("Hidden Orchard", "Some Writer", null, 1, 1, true);
        long archivedByIsbn = db.book("Plain Book", "Some Writer", "978-1-11-999999-1", 1, 1, true);
        long archivedByAuthor = db.book("Plain Book 2", "Orchard Keeper", null, 1, 1, true);
        long visible = db.book("Open Orchard", "Some Writer", null, 1, 1, false);
        CurrentUser member = new CurrentUser("member", UserRole.MEMBER, db.member());

        // A member sees only the book that is not archived, even when asking for archived books.
        assertThat(ids(search("orchard", null, member))).containsExactly(visible);
        assertThat(ids(search("orchard", true, member))).containsExactly(visible);
        PageResponse<BookResponse> isbnForMember = search("999999", null, member);
        assertThat(isbnForMember.content()).isEmpty();
        assertThat(isbnForMember.totalElements()).isZero();

        // A librarian chooses: archived only, not archived only, or everything (ordered by id).
        assertThat(ids(search("orchard", true, LIBRARIAN))).containsExactly(archivedByTitle, archivedByAuthor);
        assertThat(ids(search("orchard", false, LIBRARIAN))).containsExactly(visible);
        assertThat(ids(search("orchard", null, LIBRARIAN)))
                .containsExactly(archivedByTitle, archivedByAuthor, visible);
        assertThat(ids(search("999999", null, LIBRARIAN))).containsExactly(archivedByIsbn);
    }

    /** The old query needed DISTINCT because of the join; the new one must still give full pages without duplicates. */
    @Test
    void booksWithTwoMatchingAuthorsArePagedWithoutDuplicatesAndWithCorrectTotals() {
        List<Long> expected = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            long bookId = db.book("Book " + i, "Herbert First " + i, null, 1, 1, false);
            db.linkAuthor(bookId, db.author("Herbert Second " + i));
            expected.add(bookId);
        }
        db.book("Unrelated", "Someone Else", null, 1, 1, false);

        List<Long> seen = new ArrayList<>();
        int[] expectedSizes = {2, 2, 1};
        for (int page = 0; page < 3; page++) {
            PageResponse<BookResponse> result = bookService.search("herbert", null, LIBRARIAN, PageRequest.of(page, 2));
            assertThat(result.content()).as("page %d", page).hasSize(expectedSizes[page]);
            assertThat(result.totalElements()).isEqualTo(5);
            assertThat(result.totalPages()).isEqualTo(3);
            seen.addAll(ids(result));
        }
        assertThat(seen).containsExactlyElementsOf(expected);
    }
}
