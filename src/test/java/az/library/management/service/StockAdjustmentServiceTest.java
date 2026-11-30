package az.library.management.service;

import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.mapper.StockAdjustmentMapper;
import az.library.management.model.entity.AuthorEntity;
import az.library.management.model.entity.BookEntity;
import az.library.management.model.entity.StockAdjustmentEntity;
import az.library.management.model.enums.StockAdjustmentType;
import az.library.management.model.request.StockAdjustmentRequest;
import az.library.management.model.response.PageResponse;
import az.library.management.model.response.StockAdjustmentResponse;
import az.library.management.repository.BookRepository;
import az.library.management.repository.StockAdjustmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Unit test for StockAdjustmentService with mocked repositories: ADD/WITHDRAW rules, the limit and recorded values. */
class StockAdjustmentServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-22T08:30:00Z");
    private static final long BOOK_ID = 1L;

    private final BookRepository bookRepository = mock(BookRepository.class);
    private final StockAdjustmentRepository adjustmentRepository = mock(StockAdjustmentRepository.class);
    private final StockAdjustmentService service = new StockAdjustmentService(bookRepository, adjustmentRepository,
            Clock.fixed(NOW, ZoneOffset.UTC), new StockAdjustmentMapper());

    private static ErrorCode codeOf(Throwable e) {
        return ((ApiException) e).getErrorCode();
    }

    private static BookEntity book(int available, int total) {
        BookEntity book = new BookEntity("T", Set.of(new AuthorEntity("A", NOW)), null, total, NOW);
        ReflectionTestUtils.setField(book, "id", BOOK_ID);
        ReflectionTestUtils.setField(book, "availableCopies", available);
        return book;
    }

    /** The book is found by findByIdForUpdate (locked). */
    private BookEntity locked(int available, int total) {
        BookEntity book = book(available, total);
        when(bookRepository.findByIdForUpdate(BOOK_ID)).thenReturn(Optional.of(book));
        return book;
    }

    private static StockAdjustmentRequest add(int copies) {
        return new StockAdjustmentRequest(StockAdjustmentType.ADD, copies, "Yeni nüsxələr");
    }

    private static StockAdjustmentRequest withdraw(int copies) {
        return new StockAdjustmentRequest(StockAdjustmentType.WITHDRAW, copies, "Cildi zədələnib");
    }

    @BeforeEach
    void recordingIsPossible() {
        when(adjustmentRepository.saveAndFlush(any(StockAdjustmentEntity.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private StockAdjustmentEntity recorded() {
        ArgumentCaptor<StockAdjustmentEntity> captor = ArgumentCaptor.forClass(StockAdjustmentEntity.class);
        verify(adjustmentRepository).saveAndFlush(captor.capture());
        return captor.getValue();
    }

    @Nested
    class Add {

        @Test
        void raisesBothColumnsAndRecordsTheAfterValues() {
            BookEntity book = locked(2, 4);

            StockAdjustmentResponse response = service.adjust(BOOK_ID, add(3));

            assertThat(book.getTotalCopies()).isEqualTo(7);
            assertThat(book.getAvailableCopies()).isEqualTo(5);
            assertThat(response.totalCopiesAfter()).isEqualTo(7);
            assertThat(response.availableCopiesAfter()).isEqualTo(5);
            assertThat(recorded().getType()).isEqualTo(StockAdjustmentType.ADD);
        }

        @Test
        void reachingExactlyTheLimitIsAllowed() {
            locked(0, BookEntity.MAX_TOTAL_COPIES - 10);

            assertThat(service.adjust(BOOK_ID, add(10)).totalCopiesAfter()).isEqualTo(BookEntity.MAX_TOTAL_COPIES);
        }

        @Test
        void overTheLimitIs409WithoutChangeOrRecord() {
            BookEntity book = locked(0, BookEntity.MAX_TOTAL_COPIES - 10);

            assertThatThrownBy(() -> service.adjust(BOOK_ID, add(11)))
                    .extracting(StockAdjustmentServiceTest::codeOf)
                    .isEqualTo(ErrorCode.TOTAL_COPIES_LIMIT_EXCEEDED);
            assertThat(book.getTotalCopies()).isEqualTo(BookEntity.MAX_TOTAL_COPIES - 10);
            verify(adjustmentRepository, never()).saveAndFlush(any());
        }
    }

    @Nested
    class Withdraw {

        @Test
        void takesCopiesFromTheShelfAndRecordsTheAfterValues() {
            BookEntity book = locked(3, 5);

            StockAdjustmentResponse response = service.adjust(BOOK_ID, withdraw(2));

            assertThat(book.getTotalCopies()).isEqualTo(3);
            assertThat(book.getAvailableCopies()).isEqualTo(1);
            assertThat(response.totalCopiesAfter()).isEqualTo(3);
            assertThat(response.availableCopiesAfter()).isEqualTo(1);
        }

        @Test
        void withdrawingEveryCopyLeavesABookWithZeroCopies() {
            locked(2, 2);

            StockAdjustmentResponse response = service.adjust(BOOK_ID, withdraw(2));

            assertThat(response.totalCopiesAfter()).isZero();
            assertThat(response.availableCopiesAfter()).isZero();
        }

        @Test
        void moreThanAvailableIs409WithoutChangeOrRecord() {
            // 5 copies, but only 1 on the shelf: borrowed copies cannot be withdrawn.
            BookEntity book = locked(1, 5);

            assertThatThrownBy(() -> service.adjust(BOOK_ID, withdraw(2)))
                    .extracting(StockAdjustmentServiceTest::codeOf)
                    .isEqualTo(ErrorCode.NOT_ENOUGH_AVAILABLE_COPIES);
            assertThat(book.getAvailableCopies()).isEqualTo(1);
            verify(adjustmentRepository, never()).saveAndFlush(any());
        }
    }

    @Test
    void reasonIsStrippedBeforeItIsRecorded() {
        locked(1, 1);

        service.adjust(BOOK_ID, new StockAdjustmentRequest(StockAdjustmentType.WITHDRAW, 1, "  Itib  "));

        assertThat(recorded().getReason()).isEqualTo("Itib");
    }

    @Test
    void unknownBookIs404WithoutAnyWrite() {
        when(bookRepository.findByIdForUpdate(BOOK_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.adjust(BOOK_ID, add(1)))
                .extracting(StockAdjustmentServiceTest::codeOf)
                .isEqualTo(ErrorCode.BOOK_NOT_FOUND);
        verify(adjustmentRepository, never()).saveAndFlush(any());
    }

    @Nested
    class History {

        private final PageRequest pageable = PageRequest.of(0, 20, Sort.by("id"));

        @Test
        void unknownBookIs404WithoutQueryingTheHistory() {
            when(bookRepository.existsById(BOOK_ID)).thenReturn(false);

            assertThatThrownBy(() -> service.listForBook(BOOK_ID, pageable))
                    .extracting(StockAdjustmentServiceTest::codeOf)
                    .isEqualTo(ErrorCode.BOOK_NOT_FOUND);
            verify(adjustmentRepository, never()).findByBookId(anyLong(), any());
        }

        @Test
        void existingBookReturnsItsPagedHistory() {
            when(bookRepository.existsById(BOOK_ID)).thenReturn(true);
            StockAdjustmentEntity entry = new StockAdjustmentEntity(book(6, 7), StockAdjustmentType.ADD, 2, "Yeni", 7, 6,
                    NOW);
            when(adjustmentRepository.findByBookId(BOOK_ID, pageable)).thenReturn(new PageImpl<>(List.of(entry), pageable, 1));

            PageResponse<StockAdjustmentResponse> page = service.listForBook(BOOK_ID, pageable);

            assertThat(page.content()).singleElement().satisfies(r -> {
                assertThat(r.bookId()).isEqualTo(BOOK_ID);
                assertThat(r.type()).isEqualTo(StockAdjustmentType.ADD);
                assertThat(r.copies()).isEqualTo(2);
                assertThat(r.totalCopiesAfter()).isEqualTo(7);
                assertThat(r.availableCopiesAfter()).isEqualTo(6);
            });
            assertThat(page.totalElements()).isEqualTo(1);
        }

        @Test
        void bookWithoutAdjustmentsHasAnEmptyHistory() {
            when(bookRepository.existsById(BOOK_ID)).thenReturn(true);
            when(adjustmentRepository.findByBookId(BOOK_ID, pageable)).thenReturn(new PageImpl<>(List.of(), pageable, 0));

            assertThat(service.listForBook(BOOK_ID, pageable).content()).isEmpty();
        }
    }
}
