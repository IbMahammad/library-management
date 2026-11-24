package az.library.management.service;

import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.model.entity.BooksEntity;
import az.library.management.model.entity.StockAdjustmentsEntity;
import az.library.management.model.enums.StockAdjustmentType;
import az.library.management.model.projection.BookLockView;
import az.library.management.model.request.StockAdjustmentRequestV1;
import az.library.management.model.response.PageResponse;
import az.library.management.model.response.StockAdjustmentResponseV1;
import az.library.management.repository.BooksRepository;
import az.library.management.repository.StockAdjustmentsRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * StockAdjustmentsService üçün unit test (Mockito ilə, verilənlər bazası olmadan): ADD/WITHDRAW qaydaları, limit,
 * qorunan UPDATE-in sətir sayı və tarixçəyə yazılan dəyərlər.
 */
class StockAdjustmentsServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-22T08:30:00Z");
    private static final long BOOK_ID = 1L;

    private final BooksRepository bookRepository = mock(BooksRepository.class);
    private final StockAdjustmentsRepository adjustmentRepository = mock(StockAdjustmentsRepository.class);
    private final StockAdjustmentsService service = new StockAdjustmentsService(bookRepository, adjustmentRepository,
            Clock.fixed(NOW, ZoneOffset.UTC));

    private static ErrorCode codeOf(Throwable e) {
        return ((ApiException) e).getErrorCode();
    }

    private void locked(int available, int total) {
        when(bookRepository.lockById(BOOK_ID)).thenReturn(Optional.of(new BookLockView() {
            public int getAvailableCopies() { return available; }
            public int getTotalCopies() { return total; }
            public boolean isArchived() { return false; }
        }));
    }

    private static StockAdjustmentRequestV1 add(int copies) {
        return new StockAdjustmentRequestV1(StockAdjustmentType.ADD, copies, "Yeni nüsxələr");
    }

    private static StockAdjustmentRequestV1 withdraw(int copies) {
        return new StockAdjustmentRequestV1(StockAdjustmentType.WITHDRAW, copies, "Cildi zədələnib");
    }

    @BeforeEach
    void recordingIsPossible() {
        BooksEntity reference = mock(BooksEntity.class);
        when(reference.getId()).thenReturn(BOOK_ID);
        when(bookRepository.getReferenceById(BOOK_ID)).thenReturn(reference);
        when(adjustmentRepository.saveAndFlush(any(StockAdjustmentsEntity.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private StockAdjustmentsEntity recorded() {
        ArgumentCaptor<StockAdjustmentsEntity> captor = ArgumentCaptor.forClass(StockAdjustmentsEntity.class);
        verify(adjustmentRepository).saveAndFlush(captor.capture());
        return captor.getValue();
    }

    @Nested
    class Add {

        @Test
        void withinTheLimitLocksThenUpdatesWithTheMaximumThenRecordsTheAfterValues() {
            locked(2, 5);
            when(bookRepository.addCopies(BOOK_ID, 3, 10_000)).thenReturn(1);

            StockAdjustmentResponseV1 response = service.adjust(BOOK_ID, add(3));

            InOrder order = inOrder(bookRepository, adjustmentRepository);
            order.verify(bookRepository).lockById(BOOK_ID);
            order.verify(bookRepository).addCopies(BOOK_ID, 3, StockAdjustmentsService.MAX_TOTAL_COPIES);
            order.verify(adjustmentRepository).saveAndFlush(any());
            verify(bookRepository, never()).withdrawCopies(anyLong(), anyInt());

            StockAdjustmentsEntity entry = recorded();
            assertThat(entry.getType()).isEqualTo(StockAdjustmentType.ADD);
            assertThat(entry.getCopies()).isEqualTo(3);
            assertThat(entry.getTotalCopiesAfter()).isEqualTo(8);
            assertThat(entry.getAvailableCopiesAfter()).isEqualTo(5);
            assertThat(entry.getCreatedAt()).isEqualTo(NOW);

            assertThat(response.bookId()).isEqualTo(BOOK_ID);
            assertThat(response.type()).isEqualTo(StockAdjustmentType.ADD);
            assertThat(response.totalCopiesAfter()).isEqualTo(8);
            assertThat(response.availableCopiesAfter()).isEqualTo(5);
            assertThat(response.reason()).isEqualTo("Yeni nüsxələr");
            assertThat(response.createdAt()).isEqualTo(NOW);
        }

        @Test
        void reachingExactlyTheLimitIsAllowed() {
            locked(0, 9_990);
            when(bookRepository.addCopies(BOOK_ID, 10, 10_000)).thenReturn(1);

            service.adjust(BOOK_ID, add(10));

            assertThat(recorded().getTotalCopiesAfter()).isEqualTo(10_000);
        }

        @Test
        void overTheLimitIs409WithoutUpdateOrRecord() {
            locked(5, 9_995);

            assertThatThrownBy(() -> service.adjust(BOOK_ID, add(6)))
                    .extracting(StockAdjustmentsServiceTest::codeOf)
                    .isEqualTo(ErrorCode.TOTAL_COPIES_LIMIT_EXCEEDED);
            verify(bookRepository, never()).addCopies(anyLong(), anyInt(), anyInt());
            verify(adjustmentRepository, never()).saveAndFlush(any());
        }

        @Test
        void ignoredGuardedUpdateIsAnInvariantBreachNotABusinessError() {
            locked(2, 5);
            when(bookRepository.addCopies(BOOK_ID, 3, 10_000)).thenReturn(0);

            assertThatThrownBy(() -> service.adjust(BOOK_ID, add(3)))
                    .isInstanceOf(IllegalStateException.class)
                    .isNotInstanceOf(ApiException.class);
            verify(adjustmentRepository, never()).saveAndFlush(any());
        }
    }

    @Nested
    class Withdraw {

        @Test
        void takesCopiesFromTheShelfAndRecordsTheAfterValues() {
            locked(3, 5);
            when(bookRepository.withdrawCopies(BOOK_ID, 2)).thenReturn(1);

            StockAdjustmentResponseV1 response = service.adjust(BOOK_ID, withdraw(2));

            InOrder order = inOrder(bookRepository, adjustmentRepository);
            order.verify(bookRepository).lockById(BOOK_ID);
            order.verify(bookRepository).withdrawCopies(BOOK_ID, 2);
            order.verify(adjustmentRepository).saveAndFlush(any());
            verify(bookRepository, never()).addCopies(anyLong(), anyInt(), anyInt());
            assertThat(response.type()).isEqualTo(StockAdjustmentType.WITHDRAW);
            assertThat(response.copies()).isEqualTo(2);
            assertThat(response.totalCopiesAfter()).isEqualTo(3);
            assertThat(response.availableCopiesAfter()).isEqualTo(1);
        }

        @Test
        void leavingNoCopyOnTheShelfIsAllowed() {
            // Two copies on loan stay counted in the total.
            locked(2, 4);
            when(bookRepository.withdrawCopies(BOOK_ID, 2)).thenReturn(1);

            service.adjust(BOOK_ID, withdraw(2));

            StockAdjustmentsEntity entry = recorded();
            assertThat(entry.getTotalCopiesAfter()).isEqualTo(2);
            assertThat(entry.getAvailableCopiesAfter()).isZero();
        }

        @Test
        void withdrawingEveryCopyLeavesABookWithZeroCopies() {
            locked(2, 2);
            when(bookRepository.withdrawCopies(BOOK_ID, 2)).thenReturn(1);

            service.adjust(BOOK_ID, withdraw(2));

            StockAdjustmentsEntity entry = recorded();
            assertThat(entry.getTotalCopiesAfter()).isZero();
            assertThat(entry.getAvailableCopiesAfter()).isZero();
        }

        @Test
        void moreThanAvailableIs409WithoutUpdateOrRecord() {
            // 5 copies in total, but only 1 on the shelf: borrowed copies cannot be withdrawn.
            locked(1, 5);

            assertThatThrownBy(() -> service.adjust(BOOK_ID, withdraw(2)))
                    .extracting(StockAdjustmentsServiceTest::codeOf)
                    .isEqualTo(ErrorCode.NOT_ENOUGH_AVAILABLE_COPIES);
            verify(bookRepository, never()).withdrawCopies(anyLong(), anyInt());
            verify(adjustmentRepository, never()).saveAndFlush(any());
        }

        @Test
        void ignoredGuardedUpdateIsAnInvariantBreachNotABusinessError() {
            locked(3, 5);
            when(bookRepository.withdrawCopies(BOOK_ID, 2)).thenReturn(0);

            assertThatThrownBy(() -> service.adjust(BOOK_ID, withdraw(2)))
                    .isInstanceOf(IllegalStateException.class)
                    .isNotInstanceOf(ApiException.class);
            verify(adjustmentRepository, never()).saveAndFlush(any());
        }
    }

    @Test
    void reasonIsStrippedBeforeItIsRecorded() {
        locked(3, 5);
        when(bookRepository.withdrawCopies(BOOK_ID, 1)).thenReturn(1);

        StockAdjustmentResponseV1 response = service.adjust(BOOK_ID,
                new StockAdjustmentRequestV1(StockAdjustmentType.WITHDRAW, 1, "  Cildi zədələnib \t"));

        assertThat(recorded().getReason()).isEqualTo("Cildi zədələnib");
        assertThat(response.reason()).isEqualTo("Cildi zədələnib");
    }

    @Test
    void unknownBookIs404WithoutAnyWrite() {
        when(bookRepository.lockById(BOOK_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.adjust(BOOK_ID, add(1)))
                .extracting(StockAdjustmentsServiceTest::codeOf)
                .isEqualTo(ErrorCode.BOOK_NOT_FOUND);
        verify(bookRepository, never()).addCopies(anyLong(), anyInt(), anyInt());
        verify(bookRepository, never()).withdrawCopies(anyLong(), anyInt());
        verify(adjustmentRepository, never()).saveAndFlush(any());
    }

    @Nested
    class History {

        private final PageRequest pageable = PageRequest.of(0, 20, Sort.by("id"));

        @Test
        void unknownBookIs404WithoutQueryingTheHistory() {
            when(bookRepository.existsById(BOOK_ID)).thenReturn(false);

            assertThatThrownBy(() -> service.listForBook(BOOK_ID, pageable))
                    .extracting(StockAdjustmentsServiceTest::codeOf)
                    .isEqualTo(ErrorCode.BOOK_NOT_FOUND);
            verify(adjustmentRepository, never()).findByBookId(anyLong(), any());
        }

        @Test
        void existingBookReturnsItsPagedHistory() {
            when(bookRepository.existsById(BOOK_ID)).thenReturn(true);
            StockAdjustmentsEntity entry = new StockAdjustmentsEntity(bookRepository.getReferenceById(BOOK_ID),
                    StockAdjustmentType.ADD, 2, "Yeni", 7, 6, NOW);
            when(adjustmentRepository.findByBookId(BOOK_ID, pageable)).thenReturn(new PageImpl<>(List.of(entry), pageable, 1));

            PageResponse<StockAdjustmentResponseV1> page = service.listForBook(BOOK_ID, pageable);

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
