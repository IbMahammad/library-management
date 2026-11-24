package az.library.management.service;

import az.library.management.config.LibraryProperties;
import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.model.entity.LoanEntity;
import az.library.management.model.enums.LoanStatus;
import az.library.management.model.projection.BookLockView;
import az.library.management.model.projection.LoanLockView;
import az.library.management.model.request.LoanCreateRequestV1;
import az.library.management.model.response.LoanResponseV1;
import az.library.management.model.response.PageResponse;
import az.library.management.repository.BookRepository;
import az.library.management.repository.LoanRepository;
import az.library.management.repository.MemberRepository;
import az.library.management.security.CurrentUser;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;

/**
 * Borrow and return. Each runs in one READ COMMITTED transaction and locks rows in a fixed order (member then book,
 * loan then book), so concurrent requests never oversell, never exceed the member limit and never deadlock.
 * The full reasoning is in docs/design/transactions.md. A MEMBER may only borrow, return and read their own loans.
 */
@Service
@RequiredArgsConstructor
public class LoanService {

    private final LoanRepository loanRepository;
    private final BookRepository bookRepository;
    private final MemberRepository memberRepository;
    private final LibraryProperties properties;
    private final Clock clock;

    // READ COMMITTED is required: step 4 must see loans committed while we waited for the member lock.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public LoanResponseV1 borrow(LoanCreateRequestV1 request, CurrentUser user) {
        long memberId = request.memberId();
        long bookId = request.bookId();
        // A member borrows only for themselves; a librarian for anyone.
        if (!user.mayActFor(memberId)) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }

        // 1. Lock the member: borrows of the same member now run one after another, on every instance.
        boolean memberActive = memberRepository.lockById(memberId)
                .orElseThrow(() -> new ApiException(ErrorCode.MEMBER_NOT_FOUND));
        if (!memberActive) {
            throw new ApiException(ErrorCode.MEMBER_INACTIVE);
        }

        // 2. Lock the book. After any wait PostgreSQL returns the latest committed stock and archived flag.
        BookLockView book = bookRepository.lockById(bookId)
                .orElseThrow(() -> new ApiException(ErrorCode.BOOK_NOT_FOUND));
        if (book.isArchived()) {
            throw new ApiException(ErrorCode.BOOK_ARCHIVED);
        }

        // 3. Stock rule, checked before the limit so the stock error wins when both fail.
        if (book.getAvailableCopies() <= 0) {
            throw new ApiException(ErrorCode.BOOK_UNAVAILABLE);
        }

        // 4. Member limit. A separate statement after step 1, so it counts every committed loan of this member, and
        //    no other borrow of this member can add one until we commit.
        if (loanRepository.countActiveLoans(memberId) >= properties.maxActiveLoans()) {
            throw new ApiException(ErrorCode.LOAN_LIMIT_REACHED);
        }

        // 5. Take one copy off the shelf.
        RowCounts.requireExactlyOne(bookRepository.decrementAvailableCopies(bookId), "decrement stock of book " + bookId);

        // 6. Insert and flush now, so a database error surfaces here (and rolls back step 5), not during COMMIT.
        Instant now = clock.instant();
        LocalDate today = businessDate(now);
        LoanEntity loan = new LoanEntity(bookRepository.getReferenceById(bookId),
                memberRepository.getReferenceById(memberId), today, today.plusDays(properties.loanPeriodDays()), now);
        return toResponse(loanRepository.saveAndFlush(loan));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public LoanResponseV1 returnLoan(long loanId, CurrentUser user) {
        // 1. Lock the loan: a concurrent second return waits here and then sees RETURNED.
        LoanLockView loan = loanRepository.lockById(loanId)
                .orElseThrow(() -> new ApiException(ErrorCode.LOAN_NOT_FOUND));
        if (!user.mayActFor(loan.getMemberId())) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }

        // 2. Only an ACTIVE loan can be returned; a returned loan keeps its original return date.
        if (loan.getStatus() != LoanStatus.ACTIVE) {
            throw new ApiException(ErrorCode.LOAN_ALREADY_RETURNED);
        }

        // 3. Mark it returned, 4. put the copy back (this UPDATE locks the book row).
        RowCounts.requireExactlyOne(loanRepository.markReturned(loanId, businessDate(clock.instant())),
                "mark loan " + loanId + " returned");
        RowCounts.requireExactlyOne(bookRepository.incrementAvailableCopies(loan.getBookId()),
                "increment stock of book " + loan.getBookId());

        // 5. Fresh read: the UPDATEs above cleared the persistence context.
        return toResponse(loanRepository.findById(loanId).orElseThrow());
    }

    @Transactional(readOnly = true)
    public LoanResponseV1 get(long id, CurrentUser user) {
        LoanEntity loan = loanRepository.findById(id).orElseThrow(() -> new ApiException(ErrorCode.LOAN_NOT_FOUND));
        if (!user.mayActFor(loan.getMember().getId())) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
        return toResponse(loan);
    }

    /**
     * A librarian lists any loans; a member only their own (asking for another member's loans is 403).
     * {@code overdue = true} keeps only ACTIVE loans whose due date has passed.
     */
    @Transactional(readOnly = true)
    public PageResponse<LoanResponseV1> list(Long memberId, LoanStatus status, boolean overdue, CurrentUser user,
                                             Pageable pageable) {
        if (!user.isLibrarian()) {
            if (memberId != null && !memberId.equals(user.memberId())) {
                throw new ApiException(ErrorCode.FORBIDDEN);
            }
            memberId = user.memberId();
        }
        LocalDate dueBefore = overdue ? businessDate(clock.instant()) : null;
        return PageResponse.from(loanRepository.search(memberId, status, dueBefore, pageable), this::toResponse);
    }

    /** The calendar date of {@code instant} in the business zone, whatever the clock's own zone is. */
    private LocalDate businessDate(Instant instant) {
        return LocalDate.ofInstant(instant, properties.businessZone());
    }

    /** {@code overdue} is computed for today in the business zone, so it is never stale in the database. */
    LoanResponseV1 toResponse(LoanEntity loan) {
        boolean overdue = loan.getStatus() == LoanStatus.ACTIVE && businessDate(clock.instant()).isAfter(loan.getDueDate());
        return new LoanResponseV1(loan.getId(), loan.getBook().getId(), loan.getMember().getId(), loan.getStatus(),
                loan.getBorrowDate(), loan.getDueDate(), loan.getReturnDate(), overdue);
    }
}
