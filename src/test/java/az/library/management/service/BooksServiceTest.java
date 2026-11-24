package az.library.management.service;

import az.library.management.model.projection.BookLockView;
import az.library.management.model.request.BookUpdateRequestV1;
import az.library.management.model.response.BookResponseV1;
import az.library.management.model.request.BookCreateRequestV1;
import az.library.management.model.entity.BooksEntity;
import az.library.management.exceptions.ErrorCode;
import az.library.management.exceptions.ApiException;
import az.library.management.model.response.PageResponse;
import az.library.management.repository.BooksRepository;
import az.library.management.repository.LoansRepository;
import az.library.management.repository.StockAdjustmentsRepository;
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

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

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

/**
 * BooksService üçün unit test (Mockito ilə, verilənlər bazası olmadan). Kitab yaratma, redaktə, arxiv, silmə və
 * axtarış hallarını yoxlayır.
 */
class BooksServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-16T10:00:00Z");
    private static final long ID = 1L;
    private final BooksRepository repository = mock(BooksRepository.class);
    private final LoansRepository loanRepository = mock(LoansRepository.class);
    private final StockAdjustmentsRepository adjustmentRepository = mock(StockAdjustmentsRepository.class);
    private final BooksService service = new BooksService(repository, loanRepository, adjustmentRepository,
            Clock.fixed(NOW, ZoneOffset.UTC));

    private static DataIntegrityViolationException violation(String constraint, String sqlState) {
        return new DataIntegrityViolationException("could not execute statement",
                new ConstraintViolationException("violation", new SQLException("violation", sqlState), constraint));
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
        when(repository.saveAndFlush(any(BooksEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        BookResponseV1 response = service.create(new BookCreateRequestV1(" Əli və Nino ", "Qurban Səid", "978-9952-34-1", 4));

        assertThat(response.totalCopies()).isEqualTo(4);
        assertThat(response.availableCopies()).isEqualTo(4);
        assertThat(response.title()).isEqualTo("Əli və Nino");
        assertThat(response.archived()).isFalse();
        assertThat(response.createdAt()).isEqualTo(NOW);
    }

    @Test
    void missingIsbnIsStoredAsNullAndSkipsTheDuplicateCheck() {
        when(repository.saveAndFlush(any(BooksEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        BookResponseV1 response = service.create(new BookCreateRequestV1("T", "A", null, 1));

        assertThat(response.isbn()).isNull();
        verify(repository, never()).existsByIsbn(any());
    }

    @Test
    void duplicateIsbnIs409WithoutInsert() {
        when(repository.existsByIsbn("978-0")).thenReturn(true);

        assertThatThrownBy(() -> service.create(new BookCreateRequestV1("T", "A", "978-0", 1)))
                .extracting(BooksServiceTest::codeOf)
                .isEqualTo(ErrorCode.BOOK_ISBN_ALREADY_EXISTS);
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void raceOnTheNamedIsbnConstraintIsTranslatedTo409ButOtherViolationsAreNot() {
        when(repository.saveAndFlush(any(BooksEntity.class)))
                .thenThrow(violation("uq_book_isbn", "23505"))
                .thenThrow(violation("ck_book_available_copies", "23514"));

        assertThatThrownBy(() -> service.create(new BookCreateRequestV1("T", "A", "978-1", 1)))
                .extracting(BooksServiceTest::codeOf)
                .isEqualTo(ErrorCode.BOOK_ISBN_ALREADY_EXISTS);
        assertThatThrownBy(() -> service.create(new BookCreateRequestV1("T", "A", "978-1", 1)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void unknownBookIs404() {
        when(repository.findById(7L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.get(7L))
                .extracting(BooksServiceTest::codeOf)
                .isEqualTo(ErrorCode.BOOK_NOT_FOUND);
    }

    @Nested
    class Update {

        private final BooksEntity stored = new BooksEntity("Old title", "Old author", "111-111-111-1", 5, NOW);

        @Test
        void locksBeforeLoadingAndExcludesItsOwnIdFromTheIsbnCheck() {
            bookIsLocked();
            when(repository.findById(ID)).thenReturn(Optional.of(stored));
            when(repository.saveAndFlush(stored)).thenReturn(stored);

            BookResponseV1 response = service.update(ID, new BookUpdateRequestV1(" New title ", " New author ", "978-0-00-1"));

            InOrder order = inOrder(repository);
            order.verify(repository).lockById(ID);
            order.verify(repository).existsByIsbnAndIdNot("978-0-00-1", ID);
            order.verify(repository).findById(ID);
            order.verify(repository).saveAndFlush(stored);
            verify(repository, never()).existsByIsbn(any());
            assertThat(response.title()).isEqualTo("New title");
            assertThat(response.author()).isEqualTo("New author");
            assertThat(response.isbn()).isEqualTo("978-0-00-1");
            // Stock is not part of the edit.
            assertThat(response.totalCopies()).isEqualTo(5);
            assertThat(response.availableCopies()).isEqualTo(5);
        }

        @Test
        void nullIsbnRemovesItWithoutADuplicateCheck() {
            bookIsLocked();
            when(repository.findById(ID)).thenReturn(Optional.of(stored));
            when(repository.saveAndFlush(stored)).thenReturn(stored);

            BookResponseV1 response = service.update(ID, new BookUpdateRequestV1("T", "A", null));

            assertThat(response.isbn()).isNull();
            assertThat(stored.getIsbn()).isNull();
            verify(repository, never()).existsByIsbnAndIdNot(any(), anyLong());
        }

        @Test
        void isbnOfAnotherBookIs409WithoutWriting() {
            bookIsLocked();
            when(repository.existsByIsbnAndIdNot("978-0", ID)).thenReturn(true);

            assertThatThrownBy(() -> service.update(ID, new BookUpdateRequestV1("T", "A", "978-0")))
                    .extracting(BooksServiceTest::codeOf)
                    .isEqualTo(ErrorCode.BOOK_ISBN_ALREADY_EXISTS);
            verify(repository, never()).findById(anyLong());
            verify(repository, never()).saveAndFlush(any());
        }

        @Test
        void raceOnTheIsbnConstraintIs409() {
            bookIsLocked();
            when(repository.findById(ID)).thenReturn(Optional.of(stored));
            when(repository.saveAndFlush(stored)).thenThrow(violation("uq_book_isbn", "23505"));

            assertThatThrownBy(() -> service.update(ID, new BookUpdateRequestV1("T", "A", "978-0")))
                    .isInstanceOf(ApiException.class)
                    .extracting(BooksServiceTest::codeOf)
                    .isEqualTo(ErrorCode.BOOK_ISBN_ALREADY_EXISTS);
        }

        @Test
        void otherIntegrityViolationIsRethrown() {
            bookIsLocked();
            when(repository.findById(ID)).thenReturn(Optional.of(stored));
            when(repository.saveAndFlush(stored)).thenThrow(violation("ck_book_title", "23514"));

            assertThatThrownBy(() -> service.update(ID, new BookUpdateRequestV1("T", "A", "978-0")))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }

        @Test
        void unknownBookIs404WithoutAnyFurtherQuery() {
            when(repository.lockById(ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.update(ID, new BookUpdateRequestV1("T", "A", "978-0")))
                    .extracting(BooksServiceTest::codeOf)
                    .isEqualTo(ErrorCode.BOOK_NOT_FOUND);
            verify(repository, never()).existsByIsbnAndIdNot(any(), anyLong());
            verify(repository, never()).findById(anyLong());
            verify(repository, never()).saveAndFlush(any());
        }
    }

    @Nested
    class ArchiveAndReactivate {

        private BooksEntity reloaded(boolean archived) {
            BooksEntity book = mock(BooksEntity.class);
            when(book.getId()).thenReturn(ID);
            when(book.getTitle()).thenReturn("T");
            when(book.getAuthor()).thenReturn("A");
            when(book.isArchived()).thenReturn(archived);
            return book;
        }

        @Test
        void archiveSetsTheFlagAndReturnsTheReloadedBook() {
            BooksEntity book = reloaded(true);
            when(repository.setArchived(ID, true)).thenReturn(1);
            when(repository.findById(ID)).thenReturn(Optional.of(book));

            BookResponseV1 response = service.archive(ID);

            InOrder order = inOrder(repository);
            order.verify(repository).setArchived(ID, true);
            order.verify(repository).findById(ID);
            assertThat(response.archived()).isTrue();
            assertThat(response.id()).isEqualTo(ID);
        }

        @Test
        void reactivateClearsTheFlag() {
            BooksEntity book = reloaded(false);
            when(repository.setArchived(ID, false)).thenReturn(1);
            when(repository.findById(ID)).thenReturn(Optional.of(book));

            assertThat(service.reactivate(ID).archived()).isFalse();
            verify(repository).setArchived(ID, false);
        }

        @Test
        void archiveOfUnknownBookIs404() {
            when(repository.setArchived(ID, true)).thenReturn(0);

            assertThatThrownBy(() -> service.archive(ID))
                    .extracting(BooksServiceTest::codeOf)
                    .isEqualTo(ErrorCode.BOOK_NOT_FOUND);
            verify(repository, never()).findById(anyLong());
        }

        @Test
        void reactivateOfUnknownBookIs404() {
            when(repository.setArchived(ID, false)).thenReturn(0);

            assertThatThrownBy(() -> service.reactivate(ID))
                    .extracting(BooksServiceTest::codeOf)
                    .isEqualTo(ErrorCode.BOOK_NOT_FOUND);
            verify(repository, never()).findById(anyLong());
        }

        @Test
        void archiveNeverTakesTheLockOrTouchesStock() {
            BooksEntity book = reloaded(true);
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
                    .extracting(BooksServiceTest::codeOf)
                    .isEqualTo(ErrorCode.BOOK_HAS_HISTORY);
            verify(repository, never()).deleteBook(anyLong());
        }

        @Test
        void bookWithStockAdjustmentsIs409AndNotDeleted() {
            bookIsLocked();
            when(adjustmentRepository.existsByBookId(ID)).thenReturn(true);

            assertThatThrownBy(() -> service.delete(ID))
                    .extracting(BooksServiceTest::codeOf)
                    .isEqualTo(ErrorCode.BOOK_HAS_HISTORY);
            verify(repository, never()).deleteBook(anyLong());
        }

        @Test
        void unknownBookIs404WithoutHistoryCheckOrDelete() {
            when(repository.lockById(ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.delete(ID))
                    .extracting(BooksServiceTest::codeOf)
                    .isEqualTo(ErrorCode.BOOK_NOT_FOUND);
            verify(loanRepository, never()).existsByBookId(anyLong());
            verify(repository, never()).deleteBook(anyLong());
        }

        /** 23001 = ON DELETE RESTRICT (Hibernate reports no constraint name for it), 23503 = NO ACTION. */
        @ParameterizedTest
        @ValueSource(strings = {"23001", "23503"})
        void foreignKeyBackstopIsTranslatedTo409WhateverTheConstraintName(String sqlState) {
            bookIsLocked();
            when(repository.deleteBook(ID)).thenThrow(violation(null, sqlState));

            assertThatThrownBy(() -> service.delete(ID))
                    .isInstanceOf(ApiException.class)
                    .extracting(BooksServiceTest::codeOf)
                    .isEqualTo(ErrorCode.BOOK_HAS_HISTORY);
        }

        @Test
        void otherIntegrityViolationIsRethrown() {
            bookIsLocked();
            DataIntegrityViolationException other = violation("ck_something", "23514");
            when(repository.deleteBook(ID)).thenThrow(other);

            assertThatThrownBy(() -> service.delete(ID)).isSameAs(other);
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
            BooksEntity book = new BooksEntity("Nino_50%", "A", "978-1", 1, NOW);
            when(repository.search(any(), any(), any(), any())).thenReturn(new PageImpl<>(List.of(book), pageable, 1));

            PageResponse<BookResponseV1> page = service.search("  978-NINO_50% ", true, pageable);

            verify(repository).search("%978-nino\\_50\\%%", "%978nino\\_50\\%%", true, pageable);
            assertThat(page.content()).extracting(BookResponseV1::title).containsExactly("Nino_50%");
            assertThat(page.totalElements()).isEqualTo(1);
            assertThat(page.page()).isZero();
            assertThat(page.size()).isEqualTo(20);
        }

        @ParameterizedTest
        @ValueSource(strings = {"", "   "})
        void blankQueryMeansNoTextFilter(String q) {
            when(repository.search(any(), any(), any(), any())).thenReturn(new PageImpl<>(List.of(), pageable, 0));

            service.search(q, false, pageable);

            verify(repository).search(null, null, false, pageable);
        }

        @Test
        void nullQueryAndNullArchivedMeanNoFilterAtAll() {
            when(repository.search(any(), any(), any(), any())).thenReturn(new PageImpl<>(List.of(), pageable, 0));

            service.search(null, null, pageable);

            verify(repository).search(isNull(), isNull(), isNull(), org.mockito.ArgumentMatchers.eq(pageable));
        }

        @Test
        void hyphenOnlyQuerySearchesTitleAndAuthorButNotTheIsbn() {
            when(repository.search(any(), any(), any(), any())).thenReturn(new PageImpl<>(List.of(), pageable, 0));

            service.search("-", null, pageable);

            ArgumentCaptor<String> isbnText = ArgumentCaptor.forClass(String.class);
            verify(repository).search(org.mockito.ArgumentMatchers.eq("%-%"), isbnText.capture(), isNull(),
                    org.mockito.ArgumentMatchers.eq(pageable));
            assertThat(isbnText.getValue()).isNull();
        }

        @Test
        void searchNeverWrites() {
            when(repository.search(any(), any(), any(), any())).thenReturn(new PageImpl<>(List.of(), pageable, 0));

            service.search("x", null, pageable);

            verify(repository, never()).setArchived(anyLong(), anyBoolean());
            verify(repository, never()).saveAndFlush(any());
        }
    }
}
