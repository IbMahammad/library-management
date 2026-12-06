package az.library.management.service;

import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.mapper.BookMapper;
import az.library.management.model.entity.AuthorEntity;
import az.library.management.model.entity.BookEntity;
import az.library.management.model.enums.UserRole;
import az.library.management.model.request.BookCreateRequest;
import az.library.management.model.request.BookPatchRequest;
import az.library.management.model.request.BookUpdateRequest;
import az.library.management.model.response.BookResponse;
import az.library.management.model.response.PageResponse;
import az.library.management.repository.AuthorRepository;
import az.library.management.repository.BookRepository;
import az.library.management.repository.LoanRepository;
import az.library.management.repository.StockAdjustmentRepository;
import az.library.management.security.CurrentUser;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Unit test for BookService with mocked repositories. */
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
            adjustmentRepository, Clock.fixed(NOW, ZoneOffset.UTC), new BookMapper());

    /** An author as loaded from the database (the id is normally set by the database). */
    private static AuthorEntity author(long id, String fullName) {
        AuthorEntity author = new AuthorEntity(fullName, NOW);
        ReflectionTestUtils.setField(author, "id", id);
        return author;
    }

    private static ErrorCode codeOf(Throwable e) {
        return ((ApiException) e).getErrorCode();
    }

    /** A stored book with 5 copies, 3 of them on the shelf, locked by findByIdForUpdate. */
    private BookEntity lockedBook() {
        BookEntity book = new BookEntity("Old title", Set.of(QURBAN), "111-1111111", 5, NOW);
        ReflectionTestUtils.setField(book, "id", ID);
        ReflectionTestUtils.setField(book, "availableCopies", 3);
        when(repository.findByIdForUpdate(ID)).thenReturn(Optional.of(book));
        when(repository.saveAndFlush(book)).thenReturn(book);
        return book;
    }

    @Test
    void newBookStartsWithAllCopiesAvailable() {
        when(authorRepository.findAllById(Set.of(1L))).thenReturn(List.of(QURBAN));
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
        when(authorRepository.findAllById(Set.of(2L, 1L))).thenReturn(List.of(YUSIF, QURBAN));
        when(repository.saveAndFlush(any(BookEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        BookResponse response = service.create(new BookCreateRequest("Əli və Nino", Set.of(2L, 1L), null, 1));

        assertThat(response.authors()).containsExactly(
                new BookResponse.BookAuthor(1L, "Qurban Səid"),
                new BookResponse.BookAuthor(2L, "Yusif Vəzir Çəmənzəminli"));
    }

    @Test
    void unknownAuthorIdIs404AndNothingIsSaved() {
        // Asked for 1 and 99, only 1 exists.
        when(authorRepository.findAllById(Set.of(1L, 99L))).thenReturn(List.of(QURBAN));

        assertThatThrownBy(() -> service.create(new BookCreateRequest("T", Set.of(1L, 99L), null, 1)))
                .extracting(BookServiceTest::codeOf).isEqualTo(ErrorCode.AUTHOR_NOT_FOUND);
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void unknownBookIs404() {
        when(repository.findWithAuthorsById(ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.get(ID, LIBRARIAN))
                .extracting(BookServiceTest::codeOf).isEqualTo(ErrorCode.BOOK_NOT_FOUND);
    }

    @Nested
    class Update {

        @Test
        void locksTheBookThenReplacesTitleIsbnAndAuthorsButKeepsStock() {
            BookEntity book = lockedBook();
            when(authorRepository.findAllById(Set.of(2L))).thenReturn(List.of(YUSIF));

            BookResponse response = service.update(ID, new BookUpdateRequest(" New title ", Set.of(2L), null));

            InOrder order = inOrder(repository, authorRepository);
            order.verify(repository).findByIdForUpdate(ID);
            order.verify(authorRepository).findAllById(Set.of(2L));
            assertThat(response.title()).isEqualTo("New title");
            assertThat(response.isbn()).isNull();
            assertThat(response.authors()).containsExactly(new BookResponse.BookAuthor(2L, "Yusif Vəzir Çəmənzəminli"));
            assertThat(book.getTotalCopies()).isEqualTo(5);
            assertThat(book.getAvailableCopies()).isEqualTo(3);
        }

        @Test
        void unknownBookIs404WithoutLoadingAuthors() {
            when(repository.findByIdForUpdate(ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.update(ID, new BookUpdateRequest("T", Set.of(1L), null)))
                    .extracting(BookServiceTest::codeOf).isEqualTo(ErrorCode.BOOK_NOT_FOUND);
            verify(authorRepository, never()).findAllById(any());
        }

        @Test
        void unknownAuthorIs404AndTheBookIsNotChanged() {
            BookEntity book = lockedBook();
            when(authorRepository.findAllById(Set.of(99L))).thenReturn(List.of());

            assertThatThrownBy(() -> service.update(ID, new BookUpdateRequest("New", Set.of(99L), null)))
                    .extracting(BookServiceTest::codeOf).isEqualTo(ErrorCode.AUTHOR_NOT_FOUND);
            assertThat(book.getTitle()).isEqualTo("Old title");
            verify(repository, never()).saveAndFlush(any());
        }
    }

    @Nested
    class Patch {

        @Test
        void titleAloneIsChangedAndStrippedTheRestStaysTheSame() {
            BookEntity book = lockedBook();

            BookResponse response = service.patch(ID, new BookPatchRequest(" New title ", null, null));

            verify(repository).findByIdForUpdate(ID);
            assertThat(response.title()).isEqualTo("New title");
            assertThat(response.isbn()).isEqualTo("111-1111111");
            assertThat(response.authors()).containsExactly(new BookResponse.BookAuthor(1L, "Qurban Səid"));
            assertThat(book.getTotalCopies()).isEqualTo(5);
            assertThat(book.getAvailableCopies()).isEqualTo(3);
            verify(authorRepository, never()).findAllById(any());
        }

        @Test
        void authorsAloneAreReplacedTheRestStaysTheSame() {
            lockedBook();
            when(authorRepository.findAllById(Set.of(2L))).thenReturn(List.of(YUSIF));

            BookResponse response = service.patch(ID, new BookPatchRequest(null, Set.of(2L), null));

            assertThat(response.authors()).containsExactly(new BookResponse.BookAuthor(2L, "Yusif Vəzir Çəmənzəminli"));
            assertThat(response.title()).isEqualTo("Old title");
            assertThat(response.isbn()).isEqualTo("111-1111111");
        }

        @Test
        void isbnAloneIsChangedTheRestStaysTheSame() {
            lockedBook();

            BookResponse response = service.patch(ID, new BookPatchRequest(null, null, "978-9952-34-123-4"));

            assertThat(response.isbn()).isEqualTo("978-9952-34-123-4");
            assertThat(response.title()).isEqualTo("Old title");
            assertThat(response.authors()).containsExactly(new BookResponse.BookAuthor(1L, "Qurban Səid"));
        }

        @Test
        void emptyRequestChangesNothingButStillLocksTheBook() {
            BookEntity book = lockedBook();

            BookResponse response = service.patch(ID, new BookPatchRequest(null, null, null));

            verify(repository).findByIdForUpdate(ID);
            assertThat(response.title()).isEqualTo("Old title");
            assertThat(response.isbn()).as("null means keep, PATCH never removes the ISBN").isEqualTo("111-1111111");
            assertThat(response.authors()).containsExactly(new BookResponse.BookAuthor(1L, "Qurban Səid"));
            assertThat(book.getTotalCopies()).isEqualTo(5);
            assertThat(book.getAvailableCopies()).isEqualTo(3);
            assertThat(book.isArchived()).isFalse();
            verify(authorRepository, never()).findAllById(any());
        }

        @Test
        void anArchivedBookCanBePatchedLikeWithPutAndStaysArchived() {
            BookEntity book = lockedBook();
            book.archive();

            BookResponse response = service.patch(ID, new BookPatchRequest("New", null, null));

            assertThat(response.title()).isEqualTo("New");
            assertThat(response.archived()).isTrue();
        }

        @Test
        void unknownBookIs404WithoutLoadingAuthors() {
            when(repository.findByIdForUpdate(ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.patch(ID, new BookPatchRequest("T", Set.of(1L), null)))
                    .extracting(BookServiceTest::codeOf).isEqualTo(ErrorCode.BOOK_NOT_FOUND);
            verify(authorRepository, never()).findAllById(any());
            verify(repository, never()).saveAndFlush(any());
        }

        @Test
        void unknownAuthorIs404AndNothingIsChanged() {
            BookEntity book = lockedBook();
            when(authorRepository.findAllById(Set.of(1L, 99L))).thenReturn(List.of(QURBAN));

            assertThatThrownBy(() -> service.patch(ID, new BookPatchRequest("New", Set.of(1L, 99L), "978-1-0")))
                    .extracting(BookServiceTest::codeOf).isEqualTo(ErrorCode.AUTHOR_NOT_FOUND);
            assertThat(book.getTitle()).isEqualTo("Old title");
            assertThat(book.getIsbn()).isEqualTo("111-1111111");
            verify(repository, never()).saveAndFlush(any());
        }

        @Test
        void duplicateIsbnErrorFromTheDatabaseIsNotSwallowed() {
            // uq_book_isbn raises it on flush; GlobalExceptionHandler turns it into 409 BOOK_ISBN_ALREADY_EXISTS
            // (the mapping itself is tested in DatabaseErrorClassificationTest).
            BookEntity book = lockedBook();
            DataIntegrityViolationException duplicate = new DataIntegrityViolationException("uq_book_isbn");
            when(repository.saveAndFlush(book)).thenThrow(duplicate);

            assertThatThrownBy(() -> service.patch(ID, new BookPatchRequest(null, null, "978-9952-34-123-4")))
                    .isSameAs(duplicate);
        }
    }

    @Nested
    class ArchiveAndReactivate {

        @Test
        void archiveLocksTheBookAndSetsTheFlagWithoutTouchingStock() {
            BookEntity book = lockedBook();

            BookResponse response = service.archive(ID);

            verify(repository).findByIdForUpdate(ID);
            assertThat(response.archived()).isTrue();
            assertThat(book.getAvailableCopies()).isEqualTo(3);
        }

        @Test
        void reactivateClearsTheFlag() {
            BookEntity book = lockedBook();
            book.archive();

            assertThat(service.reactivate(ID).archived()).isFalse();
        }

        @Test
        void archiveAndReactivateOfUnknownBookAre404() {
            when(repository.findByIdForUpdate(ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.archive(ID))
                    .extracting(BookServiceTest::codeOf).isEqualTo(ErrorCode.BOOK_NOT_FOUND);
            assertThatThrownBy(() -> service.reactivate(ID))
                    .extracting(BookServiceTest::codeOf).isEqualTo(ErrorCode.BOOK_NOT_FOUND);
        }
    }

    @Nested
    class Delete {

        private BookEntity storedBook() {
            BookEntity book = new BookEntity("T", Set.of(QURBAN), null, 1, NOW);
            when(repository.findByIdForUpdate(ID)).thenReturn(Optional.of(book));
            return book;
        }

        @Test
        void bookWithoutHistoryIsDeletedAndFlushed() {
            BookEntity book = storedBook();

            service.delete(ID);

            InOrder order = inOrder(repository);
            order.verify(repository).delete(book);
            order.verify(repository).flush();
        }

        @Test
        void bookWithLoansIs409AndNotDeleted() {
            storedBook();
            when(loanRepository.existsByBookId(ID)).thenReturn(true);

            assertThatThrownBy(() -> service.delete(ID))
                    .extracting(BookServiceTest::codeOf).isEqualTo(ErrorCode.BOOK_HAS_HISTORY);
            verify(repository, never()).delete(any());
        }

        @Test
        void bookWithStockAdjustmentsIs409AndNotDeleted() {
            storedBook();
            when(adjustmentRepository.existsByBookId(ID)).thenReturn(true);

            assertThatThrownBy(() -> service.delete(ID))
                    .extracting(BookServiceTest::codeOf).isEqualTo(ErrorCode.BOOK_HAS_HISTORY);
            verify(repository, never()).delete(any());
        }

        @Test
        void unknownBookIs404WithoutHistoryCheckOrDelete() {
            when(repository.findByIdForUpdate(ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.delete(ID))
                    .extracting(BookServiceTest::codeOf).isEqualTo(ErrorCode.BOOK_NOT_FOUND);
            verify(loanRepository, never()).existsByBookId(anyLong());
            verify(repository, never()).delete(any());
        }
    }

    @Nested
    class Search {

        private final PageRequest pageable = PageRequest.of(0, 20, Sort.by("id"));

        @Test
        void queryIsOnlyStrippedLowerCasingHappensInTheDatabase() {
            BookEntity book = new BookEntity("İlyas", Set.of(QURBAN), "978-1", 1, NOW);
            when(repository.search(any(), any(), any())).thenReturn(new PageImpl<>(List.of(book), pageable, 1));

            PageResponse<BookResponse> page = service.search("  İLYAS ", true, LIBRARIAN, pageable);

            verify(repository).search("İLYAS", true, pageable);
            assertThat(page.content()).extracting(BookResponse::title).containsExactly("İlyas");
            assertThat(page.totalElements()).isEqualTo(1);
        }

        @Test
        void aClientSortIsIgnoredAndResultsAreOrderedById() {
            when(repository.findAllFiltered(any(), any())).thenReturn(new PageImpl<>(List.of(), pageable, 0));

            service.search(null, null, LIBRARIAN, PageRequest.of(1, 5, Sort.by("title").descending()));

            verify(repository).findAllFiltered(null, PageRequest.of(1, 5, Sort.by("id")));
        }

        @ParameterizedTest
        @ValueSource(strings = {"", "   "})
        void blankOrMissingQueryListsWithoutTextFilter(String q) {
            when(repository.findAllFiltered(any(), any())).thenReturn(new PageImpl<>(List.of(), pageable, 0));

            service.search(q, false, LIBRARIAN, pageable);
            service.search(null, null, LIBRARIAN, pageable);

            verify(repository).findAllFiltered(false, pageable);
            verify(repository).findAllFiltered(null, pageable);
            verify(repository, never()).search(any(), any(), any());
        }
    }

    @Test
    void aMemberNeverSeesArchivedBooks() {
        PageRequest pageable = PageRequest.of(0, 20, Sort.by("id"));
        when(repository.findAllFiltered(any(), any())).thenReturn(new PageImpl<>(List.of(), pageable, 0));
        BookEntity archived = new BookEntity("Old", Set.of(QURBAN), null, 1, NOW);
        archived.archive();
        when(repository.findWithAuthorsById(ID)).thenReturn(Optional.of(archived));

        service.search(null, true, MEMBER, pageable);

        verify(repository).findAllFiltered(false, pageable);
        assertThatThrownBy(() -> service.get(ID, MEMBER))
                .extracting(BookServiceTest::codeOf).isEqualTo(ErrorCode.BOOK_NOT_FOUND);
        assertThat(service.get(ID, LIBRARIAN).archived()).isTrue();
    }
}
