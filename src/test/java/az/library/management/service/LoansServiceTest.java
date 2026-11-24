package az.library.management.service;

import az.library.management.config.LibraryProperties;
import az.library.management.model.request.LoanCreateRequestV1;
import az.library.management.model.response.LoanResponseV1;
import az.library.management.model.entity.BooksEntity;
import az.library.management.model.entity.LoansEntity;
import az.library.management.model.enums.LoanStatus;
import az.library.management.model.entity.MembersEntity;
import az.library.management.exceptions.ErrorCode;
import az.library.management.exceptions.ApiException;
import az.library.management.repository.BooksRepository;
import az.library.management.model.projection.BookLockView;
import az.library.management.model.projection.LoanLockView;
import az.library.management.repository.LoansRepository;
import az.library.management.repository.MembersRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * LoansService üçün unit test (Mockito ilə, verilənlər bazası olmadan). Kitab götürmə və qaytarmada yoxlamaların
 * ardıcıllığını, limit qaydasını və biznes tarixini (Asia/Baku) yoxlayır.
 */
class LoansServiceTest {

    private static final ZoneId BAKU = ZoneId.of("Asia/Baku");
    private static final long BOOK_ID = 10L;
    private static final long MEMBER_ID = 20L;
    private static final long LOAN_ID = 30L;

    private LoansRepository loanRepository;
    private BooksRepository bookRepository;
    private MembersRepository memberRepository;

    @BeforeEach
    void setUp() {
        loanRepository = mock(LoansRepository.class);
        bookRepository = mock(BooksRepository.class);
        memberRepository = mock(MembersRepository.class);
    }

    private LoansService service(Instant now) {
        // The clock deliberately runs in UTC: the service must derive the date in the business zone itself.
        return new LoansService(loanRepository, bookRepository, memberRepository,
                new LibraryProperties(BAKU), Clock.fixed(now, ZoneOffset.UTC));
    }

    private LoansService service() {
        return service(Instant.parse("2026-11-16T10:00:00Z"));
    }

    private static LoanLockView lockedLoan(LoanStatus status) {
        return new LoanLockView() {
            public Long getBookId() { return BOOK_ID; }
            public LoanStatus getStatus() { return status; }
        };
    }

    private void availableCopies(int copies) {
        when(bookRepository.lockById(BOOK_ID)).thenReturn(Optional.of(lockedBook(copies, false)));
    }

    private static BookLockView lockedBook(int availableCopies, boolean archived) {
        return new BookLockView() {
            public int getAvailableCopies() { return availableCopies; }
            public int getTotalCopies() { return Math.max(availableCopies, 1); }
            public boolean isArchived() { return archived; }
        };
    }

    private void occupiedSlots(Integer... slots) {
        when(loanRepository.findActiveSlots(MEMBER_ID)).thenReturn(List.of(slots));
    }

    private void memberExists() {
        when(memberRepository.lockById(MEMBER_ID)).thenReturn(Optional.of(true));
    }

    @Nested
    class Borrow {

        @Test
        void zeroStockIsRejectedBeforeAnyWrite() {
            memberExists();
            availableCopies(0);

            assertThatThrownBy(() -> service().borrow(new LoanCreateRequestV1(BOOK_ID, MEMBER_ID)))
                    .isInstanceOf(ApiException.class)
                    .extracting(e -> ((ApiException) e).getErrorCode())
                    .isEqualTo(ErrorCode.BOOK_UNAVAILABLE);

            verify(bookRepository, never()).decrementAvailableCopies(anyLong());
            verify(loanRepository, never()).saveAndFlush(any());
        }

        @Test
        void stockIsReportedBeforeTheMemberLimitWhenBothFail() {
            memberExists();
            availableCopies(0);
            occupiedSlots(1, 2, 3);

            assertThatThrownBy(() -> service().borrow(new LoanCreateRequestV1(BOOK_ID, MEMBER_ID)))
                    .extracting(e -> ((ApiException) e).getErrorCode())
                    .isEqualTo(ErrorCode.BOOK_UNAVAILABLE);
            // The limit query is not even needed once stock fails.
            verify(loanRepository, never()).findActiveSlots(anyLong());
        }

        @Test
        void memberWithoutFreeSlotIsRejectedBeforeAnyWrite() {
            memberExists();
            availableCopies(1);
            occupiedSlots(1, 2, 3);

            assertThatThrownBy(() -> service().borrow(new LoanCreateRequestV1(BOOK_ID, MEMBER_ID)))
                    .extracting(e -> ((ApiException) e).getErrorCode())
                    .isEqualTo(ErrorCode.LOAN_LIMIT_REACHED);

            verify(bookRepository, never()).decrementAvailableCopies(anyLong());
            verify(loanRepository, never()).saveAndFlush(any());
        }

        @Test
        void unknownMemberIs404AndNoBookLockIsTaken() {
            when(memberRepository.lockById(MEMBER_ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service().borrow(new LoanCreateRequestV1(BOOK_ID, MEMBER_ID)))
                    .extracting(e -> ((ApiException) e).getErrorCode())
                    .isEqualTo(ErrorCode.MEMBER_NOT_FOUND);
            verify(bookRepository, never()).lockById(anyLong());
        }

        @Test
        void unknownBookIs404() {
            memberExists();
            when(bookRepository.lockById(BOOK_ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service().borrow(new LoanCreateRequestV1(BOOK_ID, MEMBER_ID)))
                    .extracting(e -> ((ApiException) e).getErrorCode())
                    .isEqualTo(ErrorCode.BOOK_NOT_FOUND);
        }

        @Test
        void inactiveMemberIs409BeforeAnyBookLock() {
            when(memberRepository.lockById(MEMBER_ID)).thenReturn(Optional.of(false));
            // Even a missing book is not looked up: the member rule comes first.
            when(bookRepository.lockById(BOOK_ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service().borrow(new LoanCreateRequestV1(BOOK_ID, MEMBER_ID)))
                    .isInstanceOf(ApiException.class)
                    .extracting(e -> ((ApiException) e).getErrorCode())
                    .isEqualTo(ErrorCode.MEMBER_INACTIVE);
            verify(bookRepository, never()).lockById(anyLong());
            verify(loanRepository, never()).findActiveSlots(anyLong());
            verify(bookRepository, never()).decrementAvailableCopies(anyLong());
            verify(loanRepository, never()).saveAndFlush(any());
        }

        @Test
        void archivedBookIs409BeforeStockAndLimitChecks() {
            memberExists();
            when(bookRepository.lockById(BOOK_ID)).thenReturn(Optional.of(lockedBook(2, true)));
            occupiedSlots(1, 2, 3);

            assertThatThrownBy(() -> service().borrow(new LoanCreateRequestV1(BOOK_ID, MEMBER_ID)))
                    .isInstanceOf(ApiException.class)
                    .extracting(e -> ((ApiException) e).getErrorCode())
                    .isEqualTo(ErrorCode.BOOK_ARCHIVED);
            verify(loanRepository, never()).findActiveSlots(anyLong());
            verify(bookRepository, never()).decrementAvailableCopies(anyLong());
            verify(loanRepository, never()).saveAndFlush(any());
        }

        @Test
        void archivedBookWithoutStockIsReportedAsArchived() {
            memberExists();
            when(bookRepository.lockById(BOOK_ID)).thenReturn(Optional.of(lockedBook(0, true)));

            assertThatThrownBy(() -> service().borrow(new LoanCreateRequestV1(BOOK_ID, MEMBER_ID)))
                    .extracting(e -> ((ApiException) e).getErrorCode())
                    .isEqualTo(ErrorCode.BOOK_ARCHIVED);
            verify(bookRepository, never()).decrementAvailableCopies(anyLong());
        }

        @Test
        void unknownBookIsLookedUpOnlyAfterTheMemberLock() {
            memberExists();
            when(bookRepository.lockById(BOOK_ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service().borrow(new LoanCreateRequestV1(BOOK_ID, MEMBER_ID)))
                    .extracting(e -> ((ApiException) e).getErrorCode())
                    .isEqualTo(ErrorCode.BOOK_NOT_FOUND);
            InOrder order = inOrder(memberRepository, bookRepository);
            order.verify(memberRepository).lockById(MEMBER_ID);
            order.verify(bookRepository).lockById(BOOK_ID);
            verify(loanRepository, never()).findActiveSlots(anyLong());
        }

        @Test
        void inactiveMemberTakesPrecedenceOverAnArchivedBook() {
            when(memberRepository.lockById(MEMBER_ID)).thenReturn(Optional.of(false));
            when(bookRepository.lockById(BOOK_ID)).thenReturn(Optional.of(lockedBook(0, true)));

            assertThatThrownBy(() -> service().borrow(new LoanCreateRequestV1(BOOK_ID, MEMBER_ID)))
                    .extracting(e -> ((ApiException) e).getErrorCode())
                    .isEqualTo(ErrorCode.MEMBER_INACTIVE);
        }

        @Test
        void successLocksInGlobalOrderThenDecrementsThenInsertsWithSlotAndBusinessDate() {
            // Slots 1 and 3 are taken, so the new loan must use the gap (slot 2).
            memberExists();
            availableCopies(1);
            occupiedSlots(1, 3);
            when(bookRepository.decrementAvailableCopies(BOOK_ID)).thenReturn(1);
            when(bookRepository.getReferenceById(BOOK_ID)).thenReturn(mock(BooksEntity.class));
            when(memberRepository.getReferenceById(MEMBER_ID)).thenReturn(mock(MembersEntity.class));
            when(loanRepository.saveAndFlush(any(LoansEntity.class))).thenAnswer(inv -> inv.getArgument(0));

            // 20:30 UTC on 16 Nov is 00:30 on 17 Nov in Baku (UTC+4).
            service(Instant.parse("2026-11-16T20:30:00Z")).borrow(new LoanCreateRequestV1(BOOK_ID, MEMBER_ID));

            InOrder order = inOrder(memberRepository, bookRepository, loanRepository);
            order.verify(memberRepository).lockById(MEMBER_ID);
            order.verify(bookRepository).lockById(BOOK_ID);
            order.verify(loanRepository).findActiveSlots(MEMBER_ID);
            order.verify(bookRepository).decrementAvailableCopies(BOOK_ID);
            ArgumentCaptor<LoansEntity> saved = ArgumentCaptor.forClass(LoansEntity.class);
            order.verify(loanRepository).saveAndFlush(saved.capture());

            assertThat(saved.getValue().getActiveSlot()).isEqualTo(2);
            assertThat(saved.getValue().getStatus()).isEqualTo(LoanStatus.ACTIVE);
            assertThat(saved.getValue().getBorrowDate()).isEqualTo(LocalDate.of(2026, 11, 17));
            assertThat(saved.getValue().getReturnDate()).isNull();
        }

        @Test
        void ignoredDecrementCountAbortsInsteadOfReportingSuccess() {
            memberExists();
            availableCopies(1);
            occupiedSlots();
            when(bookRepository.decrementAvailableCopies(BOOK_ID)).thenReturn(0);

            assertThatThrownBy(() -> service().borrow(new LoanCreateRequestV1(BOOK_ID, MEMBER_ID)))
                    .isInstanceOf(IllegalStateException.class)
                    .isNotInstanceOf(ApiException.class);
            verify(loanRepository, never()).saveAndFlush(any());
        }
    }

    /** The member-limit rule itself: the lowest free slot, or 409 when all three are taken. */
    @Nested
    class FirstFreeSlot {

        @Test
        void picksTheLowestFreeSlotIncludingGaps() {
            assertThat(LoansService.firstFreeSlot(List.of())).isEqualTo(1);
            assertThat(LoansService.firstFreeSlot(List.of(1))).isEqualTo(2);
            assertThat(LoansService.firstFreeSlot(List.of(2, 3))).isEqualTo(1);
            assertThat(LoansService.firstFreeSlot(List.of(1, 3))).isEqualTo(2);
            assertThat(LoansService.firstFreeSlot(List.of(3, 1))).as("order does not matter").isEqualTo(2);
        }

        @Test
        void threeOccupiedSlotsMeanTheLimitIsReached() {
            assertThatThrownBy(() -> LoansService.firstFreeSlot(List.of(1, 2, 3)))
                    .isInstanceOf(ApiException.class)
                    .extracting(e -> ((ApiException) e).getErrorCode())
                    .isEqualTo(ErrorCode.LOAN_LIMIT_REACHED);
        }
    }

    @Nested
    class Return {

        @Test
        void activeLoanIsReturnedWithBusinessDateAndStockIncrement() {
            when(loanRepository.lockById(LOAN_ID)).thenReturn(Optional.of(lockedLoan(LoanStatus.ACTIVE)));
            when(loanRepository.markReturned(eq(LOAN_ID), any())).thenReturn(1);
            when(bookRepository.incrementAvailableCopies(BOOK_ID)).thenReturn(1);
            LoansEntity reloaded = mock(LoansEntity.class, org.mockito.Answers.RETURNS_DEEP_STUBS);
            when(reloaded.getStatus()).thenReturn(LoanStatus.RETURNED);
            when(loanRepository.findById(LOAN_ID)).thenReturn(Optional.of(reloaded));

            // 19:59:59 UTC is still 23:59:59 on 16 Nov in Baku.
            LoanResponseV1 response = service(Instant.parse("2026-11-16T19:59:59Z")).returnLoan(LOAN_ID);

            InOrder order = inOrder(loanRepository, bookRepository);
            order.verify(loanRepository).lockById(LOAN_ID);
            order.verify(loanRepository).markReturned(LOAN_ID, LocalDate.of(2026, 11, 16));
            order.verify(bookRepository).incrementAvailableCopies(BOOK_ID);
            order.verify(loanRepository).findById(LOAN_ID);
            assertThat(response.status()).isEqualTo(LoanStatus.RETURNED);
        }

        @Test
        void alreadyReturnedLoanIs409AndNothingIsWritten() {
            when(loanRepository.lockById(LOAN_ID)).thenReturn(Optional.of(lockedLoan(LoanStatus.RETURNED)));

            assertThatThrownBy(() -> service().returnLoan(LOAN_ID))
                    .extracting(e -> ((ApiException) e).getErrorCode())
                    .isEqualTo(ErrorCode.LOAN_ALREADY_RETURNED);
            verify(loanRepository, never()).markReturned(anyLong(), any());
            verify(bookRepository, never()).incrementAvailableCopies(anyLong());
        }

        @Test
        void unknownLoanIs404() {
            when(loanRepository.lockById(LOAN_ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service().returnLoan(LOAN_ID))
                    .extracting(e -> ((ApiException) e).getErrorCode())
                    .isEqualTo(ErrorCode.LOAN_NOT_FOUND);
        }

        @Test
        void ignoredStatusUpdateCountAbortsBeforeStockChanges() {
            when(loanRepository.lockById(LOAN_ID)).thenReturn(Optional.of(lockedLoan(LoanStatus.ACTIVE)));
            when(loanRepository.markReturned(eq(LOAN_ID), any())).thenReturn(0);

            assertThatThrownBy(() -> service().returnLoan(LOAN_ID)).isInstanceOf(IllegalStateException.class);
            verify(bookRepository, never()).incrementAvailableCopies(anyLong());
        }

        @Test
        void ignoredStockIncrementCountAbortsTheReturn() {
            when(loanRepository.lockById(LOAN_ID)).thenReturn(Optional.of(lockedLoan(LoanStatus.ACTIVE)));
            when(loanRepository.markReturned(eq(LOAN_ID), any())).thenReturn(1);
            when(bookRepository.incrementAvailableCopies(BOOK_ID)).thenReturn(0);

            assertThatThrownBy(() -> service().returnLoan(LOAN_ID))
                    .isInstanceOf(IllegalStateException.class)
                    .isNotInstanceOf(ApiException.class);
        }
    }
}
