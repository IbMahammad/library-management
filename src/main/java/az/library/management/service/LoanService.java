package az.library.management.service;

import az.library.management.config.LibraryProperties;
import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.mapper.LoanMapper;
import az.library.management.model.entity.BookEntity;
import az.library.management.model.entity.LoanEntity;
import az.library.management.model.entity.MemberEntity;
import az.library.management.model.enums.LoanStatus;
import az.library.management.model.request.LoanCreateRequest;
import az.library.management.model.response.LoanResponse;
import az.library.management.model.response.PageResponse;
import az.library.management.repository.BookRepository;
import az.library.management.repository.LoanRepository;
import az.library.management.repository.MemberRepository;
import az.library.management.security.CurrentUser;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;

/**
 * Borrow and return. Each runs in one transaction and locks rows in a fixed order (member then book, loan then book),
 * so concurrent requests never oversell and never exceed the member limit (see docs/design/transactions.md).
 * A MEMBER may only borrow, return and read their own loans; another member's loan is 404 LOAN_NOT_FOUND for them.
 */
@Service
@RequiredArgsConstructor
public class LoanService {

    private final LoanRepository loanRepository;
    private final BookRepository bookRepository;
    private final MemberRepository memberRepository;
    private final LibraryProperties properties;
    private final Clock clock;
    private final LoanMapper loanMapper;

    @Transactional
    public LoanResponse borrow(LoanCreateRequest request, CurrentUser user) {
        if (!user.mayActFor(request.memberId())) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
        // The member is locked BEFORE the active loans are counted: a second borrow of the same member waits here
        // until we commit, and then its count already includes our new loan.
        MemberEntity member = lockActiveMember(request.memberId());
        BookEntity book = lockBorrowableBook(request.bookId(), user);
        checkLoanLimit(member);
        checkNoOverdueLoans(member);
        checkNotAlreadyBorrowed(member, book);

        book.takeOneCopy();
        LocalDate today = today();
        LoanEntity loan = new LoanEntity(book, member, today, today.plusDays(properties.loanPeriodDays()),
                clock.instant());
        return loanMapper.toResponse(loanRepository.saveAndFlush(loan));
    }

    @Transactional
    public LoanResponse returnLoan(long loanId, CurrentUser user) {
        // Locked, so a second return of the same loan waits and then sees RETURNED.
        LoanEntity loan = loanRepository.findByIdForUpdate(loanId)
                .orElseThrow(() -> new ApiException(ErrorCode.LOAN_NOT_FOUND));
        if (!user.mayActFor(loan.getMember().getId())) {
            // 404, not 403: a 403 would tell the member that a loan with this id exists.
            throw new ApiException(ErrorCode.LOAN_NOT_FOUND);
        }
        loan.markReturned(today());

        BookEntity book = bookRepository.findByIdForUpdate(loan.getBook().getId()).orElseThrow();
        book.returnOneCopy();
        return loanMapper.toResponse(loanRepository.saveAndFlush(loan));
    }

    @Transactional(readOnly = true)
    public LoanResponse get(long id, CurrentUser user) {
        LoanEntity loan = loanRepository.findById(id).orElseThrow(() -> new ApiException(ErrorCode.LOAN_NOT_FOUND));
        if (!user.mayActFor(loan.getMember().getId())) {
            // 404, not 403: a 403 would tell the member that a loan with this id exists.
            throw new ApiException(ErrorCode.LOAN_NOT_FOUND);
        }
        return loanMapper.toResponse(loan);
    }

    /**
     * A librarian lists any loans; a member only their own (asking for another member's loans is 403).
     * {@code overdue = true} keeps only ACTIVE loans whose due date has passed.
     */
    @Transactional(readOnly = true)
    public PageResponse<LoanResponse> list(Long memberId, LoanStatus status, boolean overdue, CurrentUser user,
                                           Pageable pageable) {
        if (!user.isLibrarian()) {
            if (memberId != null && !memberId.equals(user.memberId())) {
                throw new ApiException(ErrorCode.FORBIDDEN);
            }
            memberId = user.memberId();
        }
        LocalDate dueBefore = null;
        if (overdue) {
            dueBefore = today();
        }
        Pageable orderedById = PageResponse.orderedById(pageable);
        Page<LoanEntity> page = loanRepository.search(memberId, status, dueBefore, orderedById);
        return PageResponse.from(page, loanMapper::toResponse);
    }

    private MemberEntity lockActiveMember(long memberId) {
        MemberEntity member = memberRepository.findByIdForUpdate(memberId)
                .orElseThrow(() -> new ApiException(ErrorCode.MEMBER_NOT_FOUND));
        if (!member.isActive()) {
            throw new ApiException(ErrorCode.MEMBER_INACTIVE);
        }
        return member;
    }

    /** Archived is checked before stock, and stock before the member limit, so that error wins when several fail. */
    private BookEntity lockBorrowableBook(long bookId, CurrentUser user) {
        BookEntity book = bookRepository.findByIdForUpdate(bookId)
                .orElseThrow(() -> new ApiException(ErrorCode.BOOK_NOT_FOUND));
        if (book.isArchived()) {
            // For a member an archived book does not exist (GET /api/books/{id} is 404 too); a librarian is told why.
            if (!user.isLibrarian()) {
                throw new ApiException(ErrorCode.BOOK_NOT_FOUND);
            }
            throw new ApiException(ErrorCode.BOOK_ARCHIVED);
        }
        if (!book.isAvailable()) {
            throw new ApiException(ErrorCode.BOOK_UNAVAILABLE);
        }
        return book;
    }

    private void checkLoanLimit(MemberEntity member) {
        if (loanRepository.countActiveLoans(member.getId()) >= properties.maxActiveLoans()) {
            throw new ApiException(ErrorCode.LOAN_LIMIT_REACHED);
        }
    }

    /** Real-world rule: a member who keeps an overdue book cannot borrow a new one until it is returned. */
    private void checkNoOverdueLoans(MemberEntity member) {
        LocalDate today = today();
        if (loanRepository.existsByMemberIdAndStatusAndDueDateBefore(member.getId(), LoanStatus.ACTIVE, today)) {
            throw new ApiException(ErrorCode.MEMBER_HAS_OVERDUE_LOANS);
        }
    }

    /** Real-world rule: one member holds at most one copy of the same book at a time. */
    private void checkNotAlreadyBorrowed(MemberEntity member, BookEntity book) {
        if (loanRepository.existsByMemberIdAndBookIdAndStatus(member.getId(), book.getId(), LoanStatus.ACTIVE)) {
            throw new ApiException(ErrorCode.BOOK_ALREADY_BORROWED);
        }
    }

    /** Today's date in the business time zone, whatever the clock's own zone is. */
    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), properties.businessZone());
    }
}
