package az.library.management.service;

import az.library.management.model.projection.BookLockView;
import az.library.management.model.request.BookUpdateRequest;
import az.library.management.model.response.BookResponse;
import az.library.management.model.request.BookCreateRequest;
import az.library.management.model.entity.AuthorEntity;
import az.library.management.model.entity.BookEntity;
import az.library.management.exceptions.ErrorCode;
import az.library.management.exceptions.ApiException;
import az.library.management.model.response.PageResponse;
import az.library.management.repository.AuthorRepository;
import az.library.management.repository.BookRepository;
import az.library.management.repository.LoanRepository;
import az.library.management.repository.StockAdjustmentRepository;
import az.library.management.security.CurrentUser;
import az.library.management.model.enums.UserRole;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.test.util.ReflectionTestUtils;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Unit test for Service with mocked repositories. */
class BookServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-16T10:00:00Z");
    private static final long ID = 1L;
    private static final CurrentUser LIBRARIAN = new CurrentUser("librarian", UserRole.LIBRARIAN, null);
    private static final CurrentUser MEMBER = new CurrentUser("aysel", UserRole.MEMBER, 7L);
    private static final AuthorEntity QURBAN = author(1L, "Qurban Səid");
    private static final AuthorEntity YUSIF = author(2L, "Yusif Vəzir Çəmənzəminli");
    private final BookRepository repository = mock(BookRepository.class);
    private final AuthorRepository authorRepository = mock(AuthorRepository.class);
    private final LoanRepository loanRepository = mock(LoanRepository.class);
    private final StockAdjustmentRepository adjustmentRepository = mock(StockAdjustmentRepository.class);
    private final BookService service = new BookService(repository, authorRepository, loanRepository,
            adjustmentRepository, Clock.fixed(NOW, ZoneOffset.UTC));

    /** An author as loaded from the database (the id is normally set by the database). */
    private static AuthorEntity author(long id, String fullName) {
        AuthorEntity author = new AuthorEntity(fullName, NOW);
        ReflectionTestUtils.setField(author, "id", id);
        return author;
    }

    /** The lock query finds every given author, and loading them returns them. */
    private void authorsExist(AuthorEntity... authors) {
        List<Long> ids = new ArrayList<>();
        for (AuthorEntity author : authors) {
            ids.add(author.getId());
        }
        when(authorRepository.lockExistingIds(any())).thenReturn(ids);
        when(authorRepository.findAllById(ids)).thenReturn(List.of(authors));
    }

    private static ErrorCode codeOf(Throwable e) {
        return ((ApiException) e).getErrorCode();
    }

    private static BookLockView locked(int available, int total, boolean archived) {
        return new BookLockView() {
            public int getAvailableCopies() { return available; }
            public int getTotalCopies() { return total; }
            public boolean isArchived() { return archived; }
        };
    }

    private void bookIsLocked() {
        when(repository.lockById(ID)).thenReturn(Optional.of(locked(3, 5, false)));
    }

    @Test
    void newBookStartsWithAllCopiesAvailable() {
        authorsExist(QURBAN);
        when(repository.saveAndFlush(any(BookEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        BookResponse response = service.create(new BookCreateRequest(" Əli və Nino ", Set.of(1L), "978-9952-34-1", 4));

        assertThat(response.totalCopies()).isEqualTo(4);
        assertThat(response.availableCopies()).isEqualTo(4);
        assertThat(response.title()).isEqualTo("Əli və Nino");
        assertThat(response.archived()).isFalse();
        assertThat(response.createdAt()).isEqualTo(NOW);
    }

    @Test
    void bookWithTwoAuthorsListsThemOrderedById() {
        // Returned in the "wrong" order on purpose: the response must still be ordered by id.
        authorsExist(YUSIF, QURBAN);
        when(repository.saveAndFlush(any(BookEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        BookResponse response = service.create(new BookCreateRequest("Əli və Nino", Set.of(2L, 1L), null, 1));

        assertThat(response.authors()).containsExactly(
                new BookResponse.BookAuthor(1L, "Qurban Səid"),
                new BookResponse.BookAuthor(2L, "Yusif Vəzir Çəmənzəminli"));
    }

    @Test
    void unknownAuthorIdIs404AndNothingIsSaved() {
        // Asked for 1 and 99, only 1 exists.
        when(authorRepository.lockExistingIds(Set.of(1L, 99L))).thenReturn(List.of(1L));

        assertThatThrownBy(() -> service.create(new BookCreateRequest("T", Set.of(1L, 99L), null, 1)))
                .extracting(BookServiceTest::codeOf)
                .isEqualTo(ErrorCode.AUTHOR_NOT_FOUND);
        verify(authorRepository, never()).findAllById(any());
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void authorsAreLockedBeforeTheyAreLoaded() {
        authorsExist(QURBAN);
        when(repository.saveAndFlush(any(BookEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        service.create(new BookCreateRequest("T", Set.of(1L), null, 1));

        InOrder order = inOrder(authorRepository, repository);
        order.verify(authorRepository).lockExistingIds(Set.of(1L));
        order.verify(authorRepository).findAllById(List.of(1L));
        order.verify(repository).saveAndFlush(any(BookEntity.class));
    }

    @Test
    void unknownBookIs404() {
        when(repository.findById(7L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.get(7L, LIBRARIAN))
                .extracting(BookServiceTest::codeOf)
                .isEqualTo(ErrorCode.BOOK_NOT_FOUND);
    }

    @Nested
    class Update {

        private final BookEntity stored = new BookEntity("Old title", Set.of(QURBAN), "111-111-111-1", 5, NOW);

        @Test
        void locksBeforeLoadingAndExcludesItsOwnIdFromTheIsbnCheck() {
            bookIsLocked();
            authorsExist(YUSIF);
            when(repository.findById(ID)).thenReturn(Optional.of(stored));
            when(repository.saveAndFlush(stored)).thenReturn(stored);

            BookResponse response = service.update(ID, new BookUpdateRequest(" New title ", Set.of(2L), "978-0-00-1"));

            InOrder order = inOrder(repository, authorRepository);
            order.verify(repository).lockById(ID);
            order.verify(authorRepository).lockExistingIds(Set.of(2L));
            order.verify(repository).findById(ID);
            order.verify(repository).saveAndFlush(stored);
            assertThat(response.title()).isEqualTo("New title");
            // The old author is replaced, not added to.
            assertThat(response.authors()).containsExactly(new BookResponse.BookAuthor(2L, "Yusif Vəzir Çəmənzəminli"));
            assertThat(response.isbn()).isEqualTo("978-0-00-1");
            // Stock is not part of the edit.
            assertThat(response.totalCopies()).isEqualTo(5);
            assertThat(response.availableCopies()).isEqualTo(5);
        }

        @Test
        void unknownBookIs404WithoutAnyFurtherQuery() {
            when(repository.lockById(ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.update(ID, new BookUpdateRequest("T", Set.of(1L), "978-0")))
                    .extracting(BookServiceTest::codeOf)
                    .isEqualTo(ErrorCode.BOOK_NOT_FOUND);
            verify(authorRepository, never()).lockExistingIds(any());
            verify(repository, never()).findById(anyLong());
            verify(repository, never()).saveAndFlush(any());
        }

        @Test
        void unknownAuthorIs404AndTheBookIsNotChanged() {
            bookIsLocked();
            when(authorRepository.lockExistingIds(Set.of(99L))).thenReturn(List.of());

            assertThatThrownBy(() -> service.update(ID, new BookUpdateRequest("T", Set.of(99L), null)))
                    .extracting(BookServiceTest::codeOf)
                    .isEqualTo(ErrorCode.AUTHOR_NOT_FOUND);
            verify(repository, never()).saveAndFlush(any());
        }
    }

    @Nested
    class ArchiveAndReactivate {

        private BookEntity reloaded(boolean archived) {
            BookEntity book = mock(BookEntity.class);
            when(book.getId()).thenReturn(ID);
            when(book.getTitle()).thenReturn("T");
            when(book.isArchived()).thenReturn(archived);
            return book;
        }

        @Test
        void archiveSetsTheFlagAndReturnsTheReloadedBook() {
            BookEntity book = reloaded(true);
            when(repository.setArchived(ID, true)).thenReturn(1);
            when(repository.findById(ID)).thenReturn(Optional.of(book));

            BookResponse response = service.archive(ID);

            InOrder order = inOrder(repository);
            order.verify(repository).setArchived(ID, true);
            order.verify(repository).findById(ID);
            assertThat(response.archived()).isTrue();
            assertThat(response.id()).isEqualTo(ID);
        }

        @Test
        void reactivateClearsTheFlag() {
            BookEntity book = reloaded(false);
            when(repository.setArchived(ID, false)).thenReturn(1);
            when(repository.findById(ID)).thenReturn(Optional.of(book));

            assertThat(service.reactivate(ID).archived()).isFalse();
            verify(repository).setArchived(ID, false);
        }

        @Test
        void archiveOfUnknownBookIs404() {
            when(repository.setArchived(ID, true)).thenReturn(0);

            assertThatThrownBy(() -> service.archive(ID))
                    .extracting(BookServiceTest::codeOf)
                    .isEqualTo(ErrorCode.BOOK_NOT_FOUND);
            verify(repository, never()).findById(anyLong());
        }

        @Test
        void reactivateOfUnknownBookIs404() {
            when(repository.setArchived(ID, false)).thenReturn(0);

            assertThatThrownBy(() -> service.reactivate(ID))
                    .extracting(BookServiceTest::codeOf)
                    .isEqualTo(ErrorCode.BOOK_NOT_FOUND);
            verify(repository, never()).findById(anyLong());
        }

        @Test
        void archiveNeverTakesTheLockOrTouchesStock() {
            BookEntity book = reloaded(true);
            when(repository.setArchived(ID, true)).thenReturn(1);
            when(repository.findById(ID)).thenReturn(Optional.of(book));

            service.archive(ID);

            verify(repository, never()).lockById(anyLong());
            verify(repository, never()).saveAndFlush(any());
        }
    }

    @Nested
    class Delete {

        @Test
        void bookWithoutHistoryIsDeletedAfterTheLock() {
            bookIsLocked();
            when(repository.deleteBook(ID)).thenReturn(1);

            service.delete(ID);

            InOrder order = inOrder(repository, loanRepository, adjustmentRepository);
            order.verify(repository).lockById(ID);
            order.verify(loanRepository).existsByBookId(ID);
            order.verify(adjustmentRepository).existsByBookId(ID);
            order.verify(repository).deleteBook(ID);
        }

        @Test
        void bookWithLoansIs409AndNotDeleted() {
            bookIsLocked();
            when(loanRepository.existsByBookId(ID)).thenReturn(true);

            assertThatThrownBy(() -> service.delete(ID))
                    .extracting(BookServiceTest::codeOf)
                    .isEqualTo(ErrorCode.BOOK_HAS_HISTORY);
            verify(repository, never()).deleteBook(anyLong());
        }

        @Test
        void bookWithStockAdjustmentsIs409AndNotDeleted() {
            bookIsLocked();
            when(adjustmentRepository.existsByBookId(ID)).thenReturn(true);

            assertThatThrownBy(() -> service.delete(ID))
                    .extracting(BookServiceTest::codeOf)
                    .isEqualTo(ErrorCode.BOOK_HAS_HISTORY);
            verify(repository, never()).deleteBook(anyLong());
        }

        @Test
        void unknownBookIs404WithoutHistoryCheckOrDelete() {
            when(repository.lockById(ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.delete(ID))
                    .extracting(BookServiceTest::codeOf)
                    .isEqualTo(ErrorCode.BOOK_NOT_FOUND);
            verify(loanRepository, never()).existsByBookId(anyLong());
            verify(repository, never()).deleteBook(anyLong());
        }

        @Test
        void ignoredDeleteCountIsAnInvariantBreachNotABusinessError() {
            bookIsLocked();
            when(repository.deleteBook(ID)).thenReturn(0);

            assertThatThrownBy(() -> service.delete(ID))
                    .isInstanceOf(IllegalStateException.class)
                    .isNotInstanceOf(ApiException.class);
        }
    }

    @Nested
    class Search {

        private final PageRequest pageable = PageRequest.of(0, 20, Sort.by("id"));

        @Test
        void queryBecomesAnEscapedLowerCasePatternAndAHyphenFreeIsbnPattern() {
            BookEntity book = new BookEntity("Nino_50%", Set.of(QURBAN), "978-1", 1, NOW);
            when(repository.searchByText(any(), any(), any(), any())).thenReturn(new PageImpl<>(List.of(book), pageable, 1));

            PageResponse<BookResponse> page = service.search("  978-NINO_50% ", true, LIBRARIAN, pageable);

            verify(repository).searchByText("%978-nino\\_50\\%%", "%978nino\\_50\\%%", true, pageable);
            assertThat(page.content()).extracting(BookResponse::title).containsExactly("Nino_50%");
            assertThat(page.totalElements()).isEqualTo(1);
        }

        @ParameterizedTest
        @ValueSource(strings = {"", "   "})
        void blankOrMissingQueryListsWithoutTextFilter(String q) {
            when(repository.findAllFiltered(any(), any())).thenReturn(new PageImpl<>(List.of(), pageable, 0));

            service.search(q, false, LIBRARIAN, pageable);
            service.search(null, null, LIBRARIAN, pageable);

            verify(repository).findAllFiltered(false, pageable);
            verify(repository).findAllFiltered(null, pageable);
            verify(repository, never()).searchByText(any(), any(), any(), any());
        }

        @Test
        void hyphenOnlyQuerySearchesTitleAndAuthorButNotTheIsbn() {
            when(repository.searchByText(any(), any(), any(), any())).thenReturn(new PageImpl<>(List.of(), pageable, 0));

            service.search("-", null, LIBRARIAN, pageable);

            verify(repository).searchByText("%-%", null, null, pageable);
        }
    }

    @Test
    void aMemberNeverSeesArchivedBooks() {
        PageRequest pageable = PageRequest.of(0, 20, Sort.by("id"));
        when(repository.findAllFiltered(any(), any())).thenReturn(new PageImpl<>(List.of(), pageable, 0));
        BookEntity archived = new BookEntity("Old", Set.of(QURBAN), null, 1, NOW);
        ReflectionTestUtils.setField(archived, "archived", true);
        when(repository.findById(ID)).thenReturn(Optional.of(archived));

        service.search(null, true, MEMBER, pageable);

        verify(repository).findAllFiltered(false, pageable);
        assertThatThrownBy(() -> service.get(ID, MEMBER))
                .extracting(BookServiceTest::codeOf).isEqualTo(ErrorCode.BOOK_NOT_FOUND);
        assertThat(service.get(ID, LIBRARIAN).archived()).isTrue();
    }
}
