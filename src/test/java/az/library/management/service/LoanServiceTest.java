package az.library.management.service;

import az.library.management.config.LibraryProperties;
import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.mapper.LoanMapper;
import az.library.management.model.entity.AuthorEntity;
import az.library.management.model.entity.BookEntity;
import az.library.management.model.entity.LoanEntity;
import az.library.management.model.entity.MemberEntity;
import az.library.management.model.enums.LoanStatus;
import az.library.management.model.enums.UserRole;
import az.library.management.model.request.LoanCreateRequest;
import az.library.management.model.response.LoanResponse;
import az.library.management.repository.BookRepository;
import az.library.management.repository.LoanRepository;
import az.library.management.repository.MemberRepository;
import az.library.management.security.CurrentUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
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
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Unit test for LoanService with mocked repositories: rule order, lock order, the member limit and the business date. */
class LoanServiceTest {

    private static final long BOOK_ID = 10L;
    private static final long MEMBER_ID = 20L;
    private static final long LOAN_ID = 30L;
    private static final CurrentUser LIBRARIAN = new CurrentUser("librarian", UserRole.LIBRARIAN, null);
    private static final CurrentUser OWNER = new CurrentUser("owner", UserRole.MEMBER, MEMBER_ID);
    private static final CurrentUser OTHER_MEMBER = new CurrentUser("other", UserRole.MEMBER, 99L);
    // 20:30 UTC on 16 Nov is already 17 Nov in Baku.
    private static final PageRequest PAGE = PageRequest.of(0, 20, Sort.by("id"));
    private static final Instant LATE_EVENING_UTC = Instant.parse("2026-11-16T20:30:00Z");

    private final LoanRepository loanRepository = mock(LoanRepository.class);
    private final BookRepository bookRepository = mock(BookRepository.class);
    private final MemberRepository memberRepository = mock(MemberRepository.class);
    private LoanMapper mapper;
    private LoanService service;

    @BeforeEach
    void setUp() {
        // The clock runs in UTC on purpose: the service must convert to the business zone itself.
        LibraryProperties properties = new LibraryProperties(ZoneId.of("Asia/Baku"), 3, 14);
        Clock clock = Clock.fixed(LATE_EVENING_UTC, ZoneOffset.UTC);
        mapper = new LoanMapper(clock, properties);
        service = new LoanService(loanRepository, bookRepository, memberRepository, properties, clock, mapper);
    }

    private static <T> T withId(T entity, long id) {
        ReflectionTestUtils.setField(entity, "id", id);
        return entity;
    }

    private static BookEntity newBook(int totalCopies, int availableCopies, boolean archived) {
        BookEntity book = withId(new BookEntity("T", Set.of(new AuthorEntity("A", Instant.EPOCH)), null, totalCopies,
                Instant.EPOCH), BOOK_ID);
        ReflectionTestUtils.setField(book, "availableCopies", availableCopies);
        ReflectionTestUtils.setField(book, "archived", archived);
        return book;
    }

    private static MemberEntity newMember(boolean active) {
        MemberEntity member = withId(new MemberEntity("M", "m@x.az", Instant.EPOCH), MEMBER_ID);
        if (!active) {
            member.deactivate();
        }
        return member;
    }

    private static LoanEntity activeLoan(BookEntity book, LocalDate borrowDate, LocalDate dueDate) {
        return withId(new LoanEntity(book, newMember(true), borrowDate, dueDate, Instant.EPOCH), LOAN_ID);
    }

    private void member(boolean active) {
        when(memberRepository.findByIdForUpdate(MEMBER_ID)).thenReturn(Optional.of(newMember(active)));
    }

    private BookEntity book(int availableCopies, boolean archived) {
        BookEntity book = newBook(5, availableCopies, archived);
        when(bookRepository.findByIdForUpdate(BOOK_ID)).thenReturn(Optional.of(book));
        return book;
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
    void anArchivedBookIsNotFoundForAMemberButArchivedForALibrarian() {
        member(true);
        book(1, true);
        LoanCreateRequest request = new LoanCreateRequest(BOOK_ID, MEMBER_ID);

        assertThatThrownBy(() -> service.borrow(request, OWNER))
                .extracting(e -> ((ApiException) e).getErrorCode()).isEqualTo(ErrorCode.BOOK_NOT_FOUND);
        assertThatThrownBy(() -> service.borrow(request, LIBRARIAN))
                .extracting(e -> ((ApiException) e).getErrorCode()).isEqualTo(ErrorCode.BOOK_ARCHIVED);
    }

    @Test
    void borrowChecksMemberThenBookThenStockThenLimit() {
        when(memberRepository.findByIdForUpdate(MEMBER_ID)).thenReturn(Optional.empty());
        assertThat(borrowError()).isEqualTo(ErrorCode.MEMBER_NOT_FOUND);

        member(false);
        assertThat(borrowError()).isEqualTo(ErrorCode.MEMBER_INACTIVE);

        member(true);
        when(bookRepository.findByIdForUpdate(BOOK_ID)).thenReturn(Optional.empty());
        assertThat(borrowError()).isEqualTo(ErrorCode.BOOK_NOT_FOUND);

        book(1, true);
        assertThat(borrowError()).isEqualTo(ErrorCode.BOOK_ARCHIVED);

        // Stock wins over the limit when both fail.
        book(0, false);
        when(loanRepository.countActiveLoans(MEMBER_ID)).thenReturn(3L);
        assertThat(borrowError()).isEqualTo(ErrorCode.BOOK_UNAVAILABLE);

        BookEntity available = book(1, false);
        assertThat(borrowError()).isEqualTo(ErrorCode.LOAN_LIMIT_REACHED);

        assertThat(available.getAvailableCopies()).as("no copy taken when a rule fails").isEqualTo(1);
        verify(loanRepository, never()).saveAndFlush(any());
    }

    @Test
    void borrowLocksMemberBeforeBookAndCountsAfterTheLocks() {
        member(true);
        BookEntity book = book(1, false);
        when(loanRepository.countActiveLoans(MEMBER_ID)).thenReturn(2L);
        when(loanRepository.saveAndFlush(any())).thenAnswer(inv -> withId(inv.getArgument(0, LoanEntity.class), LOAN_ID));

        LoanResponse loan = service.borrow(new LoanCreateRequest(BOOK_ID, MEMBER_ID), LIBRARIAN);

        InOrder order = inOrder(memberRepository, bookRepository, loanRepository);
        order.verify(memberRepository).findByIdForUpdate(MEMBER_ID);
        order.verify(bookRepository).findByIdForUpdate(BOOK_ID);
        order.verify(loanRepository).countActiveLoans(MEMBER_ID);
        order.verify(loanRepository).saveAndFlush(any());
        assertThat(book.getAvailableCopies()).as("one copy taken").isZero();
        assertThat(loan).isEqualTo(new LoanResponse(LOAN_ID, BOOK_ID, MEMBER_ID, LoanStatus.ACTIVE,
                LocalDate.of(2026, 11, 17), LocalDate.of(2026, 12, 1), null, false));
    }

    @Test
    void returnMarksTheLoanReturnedAndPutsTheCopyBack() {
        BookEntity book = book(0, false);
        LoanEntity loan = activeLoan(book, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 15));
        when(loanRepository.findByIdForUpdate(LOAN_ID)).thenReturn(Optional.of(loan));
        when(loanRepository.saveAndFlush(loan)).thenReturn(loan);

        LoanResponse response = service.returnLoan(LOAN_ID, LIBRARIAN);

        InOrder order = inOrder(loanRepository, bookRepository);
        order.verify(loanRepository).findByIdForUpdate(LOAN_ID);
        order.verify(bookRepository).findByIdForUpdate(BOOK_ID);
        assertThat(response.status()).isEqualTo(LoanStatus.RETURNED);
        assertThat(response.returnDate()).isEqualTo(LocalDate.of(2026, 11, 17));
        assertThat(book.getAvailableCopies()).isEqualTo(1);
    }

    @Test
    void returnRejectsUnknownAndAlreadyReturnedLoansWithoutChangingStock() {
        when(loanRepository.findByIdForUpdate(LOAN_ID)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.returnLoan(LOAN_ID, LIBRARIAN))
                .extracting(e -> ((ApiException) e).getErrorCode()).isEqualTo(ErrorCode.LOAN_NOT_FOUND);

        BookEntity book = book(0, false);
        LoanEntity returned = activeLoan(book, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 15));
        returned.markReturned(LocalDate.of(2026, 11, 2));
        when(loanRepository.findByIdForUpdate(LOAN_ID)).thenReturn(Optional.of(returned));
        assertThatThrownBy(() -> service.returnLoan(LOAN_ID, LIBRARIAN))
                .extracting(e -> ((ApiException) e).getErrorCode()).isEqualTo(ErrorCode.LOAN_ALREADY_RETURNED);

        assertThat(returned.getReturnDate()).as("first return date kept").isEqualTo(LocalDate.of(2026, 11, 2));
        assertThat(book.getAvailableCopies()).isZero();
        verify(bookRepository, never()).findByIdForUpdate(anyLong());
    }

    @Test
    void aMemberMayBorrowReturnAndReadOnlyForThemselves() {
        assertThatThrownBy(() -> service.borrow(new LoanCreateRequest(BOOK_ID, MEMBER_ID), OTHER_MEMBER))
                .extracting(e -> ((ApiException) e).getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN);
        verify(memberRepository, never()).findByIdForUpdate(anyLong());

        LoanEntity loan = activeLoan(newBook(1, 0, false), LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 15));
        when(loanRepository.findByIdForUpdate(LOAN_ID)).thenReturn(Optional.of(loan));
        // Another member's loan is reported as not found, so a member cannot learn that it exists.
        assertThatThrownBy(() -> service.returnLoan(LOAN_ID, OTHER_MEMBER))
                .extracting(e -> ((ApiException) e).getErrorCode()).isEqualTo(ErrorCode.LOAN_NOT_FOUND);
        assertThat(loan.getStatus()).isEqualTo(LoanStatus.ACTIVE);
        verify(bookRepository, never()).findByIdForUpdate(anyLong());

        when(loanRepository.findById(LOAN_ID)).thenReturn(Optional.of(loan));
        assertThatThrownBy(() -> service.get(LOAN_ID, OTHER_MEMBER))
                .extracting(e -> ((ApiException) e).getErrorCode()).isEqualTo(ErrorCode.LOAN_NOT_FOUND);
        // The owner and a librarian still see it.
        assertThat(service.get(LOAN_ID, OWNER).status()).isEqualTo(LoanStatus.ACTIVE);
        assertThat(service.get(LOAN_ID, LIBRARIAN).status()).isEqualTo(LoanStatus.ACTIVE);

        assertThatThrownBy(() -> service.list(MEMBER_ID, null, false, OTHER_MEMBER, PAGE))
                .extracting(e -> ((ApiException) e).getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN);
    }

    @Test
    void aMemberListsOnlyTheirOwnLoans() {
        when(loanRepository.search(any(), any(), any(), any())).thenReturn(Page.empty());

        service.list(null, LoanStatus.ACTIVE, false, OWNER, PAGE);

        verify(loanRepository).search(MEMBER_ID, LoanStatus.ACTIVE, null, PAGE);
    }

    @Test
    void overdueMeansActiveAndDueBeforeTodayInTheBusinessZone() {
        when(loanRepository.search(any(), any(), any(), any())).thenReturn(Page.empty());

        service.list(null, null, true, LIBRARIAN, PAGE);

        verify(loanRepository).search(null, null, LocalDate.of(2026, 11, 17), PAGE);
    }

    @Test
    void anActiveLoanIsOverdueOnlyAfterItsDueDate() {
        BookEntity book = newBook(2, 0, false);
        LoanEntity dueToday = activeLoan(book, LocalDate.of(2026, 11, 3), LocalDate.of(2026, 11, 17));
        LoanEntity dueYesterday = activeLoan(book, LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 16));

        assertThat(mapper.toResponse(dueToday).overdue()).isFalse();
        assertThat(mapper.toResponse(dueYesterday).overdue()).isTrue();
    }

    @Test
    void aMemberWithAnOverdueLoanCannotBorrow() {
        member(true);
        book(1, false);
        // The clock is 16 Nov 20:30 UTC, which is already 17 Nov in Baku: that is "today" for the overdue check.
        when(loanRepository.existsByMemberIdAndStatusAndDueDateBefore(MEMBER_ID, LoanStatus.ACTIVE,
                LocalDate.of(2026, 11, 17))).thenReturn(true);

        assertThat(borrowError()).isEqualTo(ErrorCode.MEMBER_HAS_OVERDUE_LOANS);
    }

    @Test
    void aMemberCannotHoldTwoCopiesOfTheSameBook() {
        member(true);
        book(1, false);
        when(loanRepository.existsByMemberIdAndBookIdAndStatus(MEMBER_ID, BOOK_ID, LoanStatus.ACTIVE))
                .thenReturn(true);

        assertThat(borrowError()).isEqualTo(ErrorCode.BOOK_ALREADY_BORROWED);
    }

    @Test
    void theLoanLimitIsCheckedBeforeOverdueLoans() {
        member(true);
        book(1, false);
        when(loanRepository.countActiveLoans(MEMBER_ID)).thenReturn(3L);
        when(loanRepository.existsByMemberIdAndStatusAndDueDateBefore(anyLong(), any(), any())).thenReturn(true);

        assertThat(borrowError()).isEqualTo(ErrorCode.LOAN_LIMIT_REACHED);
    }
}
