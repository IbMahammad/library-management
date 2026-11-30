package az.library.management.service;

import az.library.management.config.LibraryProperties;
import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.model.entity.AuthorEntity;
import az.library.management.model.entity.BookEntity;
import az.library.management.model.entity.LoanEntity;
import az.library.management.model.entity.MemberEntity;
import az.library.management.model.enums.LoanStatus;
import az.library.management.model.projection.BookLockView;
import az.library.management.model.projection.LoanLockView;
import az.library.management.model.request.LoanCreateRequest;
import az.library.management.model.response.LoanResponse;
import az.library.management.repository.BookRepository;
import az.library.management.repository.LoanRepository;
import az.library.management.repository.MemberRepository;
import az.library.management.security.CurrentUser;
import az.library.management.model.enums.UserRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;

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

/** Unit test for LoanService with mocked repositories: rule order, the member limit and the business date. */
class LoanServiceTest {

    private static final long BOOK_ID = 10L;
    private static final long MEMBER_ID = 20L;
    private static final long LOAN_ID = 30L;
    // 20:30 UTC on 16 Nov is already 17 Nov in Baku.
    private static final CurrentUser LIBRARIAN = new CurrentUser("librarian", UserRole.LIBRARIAN, null);
    private static final CurrentUser OWNER = new CurrentUser("owner", UserRole.MEMBER, MEMBER_ID);
    private static final CurrentUser OTHER_MEMBER = new CurrentUser("other", UserRole.MEMBER, 99L);
    private static final Instant LATE_EVENING_UTC = Instant.parse("2026-11-16T20:30:00Z");

    private final LoanRepository loanRepository = mock(LoanRepository.class);
    private final BookRepository bookRepository = mock(BookRepository.class);
    private final MemberRepository memberRepository = mock(MemberRepository.class);
    private LoanService service;

    @BeforeEach
    void setUp() {
        // The clock runs in UTC on purpose: the service must convert to the business zone itself.
        service = new LoanService(loanRepository, bookRepository, memberRepository,
                new LibraryProperties(ZoneId.of("Asia/Baku"), 3, 14), Clock.fixed(LATE_EVENING_UTC, ZoneOffset.UTC));
        when(bookRepository.getReferenceById(BOOK_ID)).thenReturn(entity(new BookEntity("T", Set.of(new AuthorEntity("A", Instant.EPOCH)), null, 1, Instant.EPOCH), BOOK_ID));
        when(memberRepository.getReferenceById(MEMBER_ID)).thenReturn(entity(new MemberEntity("M", "m@x.az", Instant.EPOCH), MEMBER_ID));
    }

    private static <T> T entity(T entity, long id) {
        ReflectionTestUtils.setField(entity, "id", id);
        return entity;
    }

    private void member(boolean active) {
        when(memberRepository.lockById(MEMBER_ID)).thenReturn(Optional.of(active));
    }

    private void book(int availableCopies, boolean archived) {
        when(bookRepository.lockById(BOOK_ID)).thenReturn(Optional.of(new BookLockView() {
            public int getAvailableCopies() { return availableCopies; }
            public int getTotalCopies() { return 5; }
            public boolean isArchived() { return archived; }
        }));
    }

    private ErrorCode borrowError() {
        try {
            service.borrow(new LoanCreateRequest(BOOK_ID, MEMBER_ID), LIBRARIAN);
        } catch (ApiException e) {
            return e.getErrorCode();
        }
        throw new AssertionError("expected an ApiException");
    }

    @Test
    void borrowChecksMemberThenBookThenStockThenLimit() {
        when(memberRepository.lockById(MEMBER_ID)).thenReturn(Optional.empty());
        assertThat(borrowError()).isEqualTo(ErrorCode.MEMBER_NOT_FOUND);

        member(false);
        assertThat(borrowError()).isEqualTo(ErrorCode.MEMBER_INACTIVE);

        member(true);
        when(bookRepository.lockById(BOOK_ID)).thenReturn(Optional.empty());
        assertThat(borrowError()).isEqualTo(ErrorCode.BOOK_NOT_FOUND);

        book(1, true);
        assertThat(borrowError()).isEqualTo(ErrorCode.BOOK_ARCHIVED);

        // Stock wins over the limit when both fail.
        book(0, false);
        when(loanRepository.countActiveLoans(MEMBER_ID)).thenReturn(3L);
        assertThat(borrowError()).isEqualTo(ErrorCode.BOOK_UNAVAILABLE);

        book(1, false);
        assertThat(borrowError()).isEqualTo(ErrorCode.LOAN_LIMIT_REACHED);

        verify(bookRepository, never()).decrementAvailableCopies(anyLong());
        verify(loanRepository, never()).saveAndFlush(any());
    }

    @Test
    void borrowLocksMemberBeforeBookAndCountsAfterTheLocks() {
        member(true);
        book(1, false);
        when(loanRepository.countActiveLoans(MEMBER_ID)).thenReturn(2L);
        when(bookRepository.decrementAvailableCopies(BOOK_ID)).thenReturn(1);
        when(loanRepository.saveAndFlush(any())).thenAnswer(inv -> entity(inv.getArgument(0, LoanEntity.class), LOAN_ID));

        LoanResponse loan = service.borrow(new LoanCreateRequest(BOOK_ID, MEMBER_ID), LIBRARIAN);

        InOrder order = inOrder(memberRepository, bookRepository, loanRepository);
        order.verify(memberRepository).lockById(MEMBER_ID);
        order.verify(bookRepository).lockById(BOOK_ID);
        order.verify(loanRepository).countActiveLoans(MEMBER_ID);
        order.verify(bookRepository).decrementAvailableCopies(BOOK_ID);
        order.verify(loanRepository).saveAndFlush(any());
        assertThat(loan).isEqualTo(new LoanResponse(LOAN_ID, BOOK_ID, MEMBER_ID, LoanStatus.ACTIVE,
                LocalDate.of(2026, 11, 17), LocalDate.of(2026, 12, 1), null, false));
    }

    @Test
    void borrowFailsWhenTheGuardedDecrementChangesNoRow() {
        member(true);
        book(1, false);
        when(bookRepository.decrementAvailableCopies(BOOK_ID)).thenReturn(0);

        assertThatThrownBy(() -> service.borrow(new LoanCreateRequest(BOOK_ID, MEMBER_ID), LIBRARIAN))
                .isInstanceOf(IllegalStateException.class);
        verify(loanRepository, never()).saveAndFlush(any());
    }

    @Test
    void returnMarksTheLoanReturnedAndPutsTheCopyBack() {
        when(loanRepository.lockById(LOAN_ID)).thenReturn(Optional.of(lockedLoan(LoanStatus.ACTIVE)));
        when(loanRepository.markReturned(eq(LOAN_ID), any())).thenReturn(1);
        when(bookRepository.incrementAvailableCopies(BOOK_ID)).thenReturn(1);
        LoanEntity stored = entity(new LoanEntity(bookRepository.getReferenceById(BOOK_ID),
                memberRepository.getReferenceById(MEMBER_ID), LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 15),
                Instant.EPOCH), LOAN_ID);
        when(loanRepository.findById(LOAN_ID)).thenReturn(Optional.of(stored));

        service.returnLoan(LOAN_ID, LIBRARIAN);

        ArgumentCaptor<LocalDate> date = ArgumentCaptor.forClass(LocalDate.class);
        InOrder order = inOrder(loanRepository, bookRepository);
        order.verify(loanRepository).lockById(LOAN_ID);
        order.verify(loanRepository).markReturned(eq(LOAN_ID), date.capture());
        order.verify(bookRepository).incrementAvailableCopies(BOOK_ID);
        assertThat(date.getValue()).isEqualTo(LocalDate.of(2026, 11, 17));
    }

    @Test
    void returnRejectsUnknownAndAlreadyReturnedLoansWithoutWriting() {
        when(loanRepository.lockById(LOAN_ID)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.returnLoan(LOAN_ID, LIBRARIAN))
                .extracting(e -> ((ApiException) e).getErrorCode()).isEqualTo(ErrorCode.LOAN_NOT_FOUND);

        when(loanRepository.lockById(LOAN_ID)).thenReturn(Optional.of(lockedLoan(LoanStatus.RETURNED)));
        assertThatThrownBy(() -> service.returnLoan(LOAN_ID, LIBRARIAN))
                .extracting(e -> ((ApiException) e).getErrorCode()).isEqualTo(ErrorCode.LOAN_ALREADY_RETURNED);

        verify(loanRepository, never()).markReturned(anyLong(), any());
        verify(bookRepository, never()).incrementAvailableCopies(anyLong());
    }

    private static LoanLockView lockedLoan(LoanStatus status) {
        return new LoanLockView() {
            public Long getBookId() { return BOOK_ID; }
            public Long getMemberId() { return MEMBER_ID; }
            public LoanStatus getStatus() { return status; }
        };
    }

    @Test
    void aMemberMayBorrowReturnAndReadOnlyForThemselves() {
        assertThatThrownBy(() -> service.borrow(new LoanCreateRequest(BOOK_ID, MEMBER_ID), OTHER_MEMBER))
                .extracting(e -> ((ApiException) e).getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN);
        verify(memberRepository, never()).lockById(anyLong());

        when(loanRepository.lockById(LOAN_ID)).thenReturn(Optional.of(lockedLoan(LoanStatus.ACTIVE)));
        assertThatThrownBy(() -> service.returnLoan(LOAN_ID, OTHER_MEMBER))
                .extracting(e -> ((ApiException) e).getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN);
        verify(loanRepository, never()).markReturned(anyLong(), any());

        assertThatThrownBy(() -> service.list(MEMBER_ID, null, false, OTHER_MEMBER, Pageable.unpaged()))
                .extracting(e -> ((ApiException) e).getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN);
    }

    @Test
    void aMemberListsOnlyTheirOwnLoans() {
        when(loanRepository.search(any(), any(), any(), any())).thenReturn(Page.empty());

        service.list(null, LoanStatus.ACTIVE, false, OWNER, Pageable.unpaged());

        verify(loanRepository).search(MEMBER_ID, LoanStatus.ACTIVE, null, Pageable.unpaged());
    }

    @Test
    void overdueMeansActiveAndDueBeforeTodayInTheBusinessZone() {
        when(loanRepository.search(any(), any(), any(), any())).thenReturn(Page.empty());

        service.list(null, null, true, LIBRARIAN, Pageable.unpaged());

        verify(loanRepository).search(null, null, LocalDate.of(2026, 11, 17), Pageable.unpaged());
    }

    @Test
    void anActiveLoanIsOverdueOnlyAfterItsDueDate() {
        LoanEntity dueToday = entity(new LoanEntity(bookRepository.getReferenceById(BOOK_ID),
                memberRepository.getReferenceById(MEMBER_ID), LocalDate.of(2026, 11, 3), LocalDate.of(2026, 11, 17),
                Instant.EPOCH), LOAN_ID);
        LoanEntity dueYesterday = entity(new LoanEntity(bookRepository.getReferenceById(BOOK_ID),
                memberRepository.getReferenceById(MEMBER_ID), LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 16),
                Instant.EPOCH), LOAN_ID + 1);

        assertThat(service.toResponse(dueToday).overdue()).isFalse();
        assertThat(service.toResponse(dueYesterday).overdue()).isTrue();
    }
}
