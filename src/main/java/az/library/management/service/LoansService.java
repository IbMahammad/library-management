package az.library.management.service;

import az.library.management.config.LibraryProperties;
import az.library.management.exceptions.BookArchivedException;
import az.library.management.exceptions.BookNotFoundException;
import az.library.management.exceptions.BookUnavailableException;
import az.library.management.exceptions.LoanAlreadyReturnedException;
import az.library.management.exceptions.LoanLimitReachedException;
import az.library.management.exceptions.LoanNotFoundException;
import az.library.management.exceptions.MemberInactiveException;
import az.library.management.exceptions.MemberNotFoundException;
import az.library.management.model.entity.LoansEntity;
import az.library.management.model.enums.LoanStatus;
import az.library.management.model.projection.BookLockView;
import az.library.management.model.projection.LoanLockView;
import az.library.management.model.request.LoanCreateRequestV1;
import az.library.management.model.response.LoanResponseV1;
import az.library.management.model.response.PageResponse;
import az.library.management.repository.BooksRepository;
import az.library.management.repository.LoansRepository;
import az.library.management.repository.MembersRepository;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Borrow and return. Why each step is safe under concurrent requests (also across several application instances) is
 * explained in {@code docs/design/transactions.md}. In short:
 * <ul>
 *   <li>one READ COMMITTED transaction per operation;</li>
 *   <li>row locks always in the same order: member then book (borrow), loan then book (return), so no deadlock;</li>
 *   <li>lock queries return plain values read from the locked row, never a possibly stale entity;</li>
 *   <li>stock changes only through guarded {@code UPDATE}s whose row count is checked;</li>
 *   <li>the member limit is also enforced by the database (unique index on the member's active-loan slots).</li>
 * </ul>
 */
@Service
public class LoansService {

    private final LoansRepository loanRepository;
    private final BooksRepository bookRepository;
    private final MembersRepository memberRepository;
    private final LibraryProperties properties;
    private final Clock clock;

    public LoansService(LoansRepository loanRepository, BooksRepository bookRepository, MembersRepository memberRepository,
                        LibraryProperties properties, Clock clock) {
        this.loanRepository = loanRepository;
        this.bookRepository = bookRepository;
        this.memberRepository = memberRepository;
        this.properties = properties;
        this.clock = clock;
    }

    // READ COMMITTED is required, not just the default: step 4 must see loans committed while we waited for the
    // member lock. Under REPEATABLE READ it would read an older snapshot (see transactions.md, section 2).
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public LoanResponseV1 borrow(LoanCreateRequestV1 request) {
        long memberId = request.memberId();
        long bookId = request.bookId();

        // 1. Lock the member: borrows (and deactivation) of the same member now run one after another, on every
        //    application instance. After any wait PostgreSQL returns the latest committed active flag.
        boolean memberActive = memberRepository.lockById(memberId)
                .orElseThrow(() -> new MemberNotFoundException(memberId));
        if (!memberActive) {
            throw new MemberInactiveException(memberId);
        }

        // 2. Lock the book. After any wait PostgreSQL returns the latest committed stock and archived flag.
        BookLockView book = bookRepository.lockById(bookId)
                .orElseThrow(() -> new BookNotFoundException(bookId));
        if (book.isArchived()) {
            throw new BookArchivedException(bookId);
        }

        // 3. Stock rule. Checked before the member limit, so the stock error wins when both rules fail.
        if (book.getAvailableCopies() <= 0) {
            throw new BookUnavailableException(bookId);
        }

        // 4. Member limit. Each ACTIVE loan holds one numbered slot (1..3); no free slot means 3 ACTIVE loans.
        //    This must be its own statement, run after step 1: it then sees every committed borrow and return of
        //    this member. The unique index on (member_id, active_slot) for ACTIVE loans is the database backstop.
        int slot = firstFreeSlot(loanRepository.findActiveSlots(memberId));

        // 5. Take one copy off the shelf.
        RowCounts.requireExactlyOne(bookRepository.decrementAvailableCopies(bookId), "decrement stock of book " + bookId);

        // 6. Insert the loan and flush now: a database error is raised here, inside the method (and rolls back step 5),
        //    instead of during COMMIT, where it would be reported as an unknown-outcome commit failure.
        //    The clock is read once, so borrowDate and createdAt always describe the same moment.
        Instant now = clock.instant();
        LoansEntity loan = new LoansEntity(bookRepository.getReferenceById(bookId), memberRepository.getReferenceById(memberId),
                slot, businessDate(now), now);
        return toResponse(loanRepository.saveAndFlush(loan));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public LoanResponseV1 returnLoan(long loanId) {
        // 1. Lock the loan: a concurrent second return waits here and then sees RETURNED.
        LoanLockView loan = loanRepository.lockById(loanId)
                .orElseThrow(() -> new LoanNotFoundException(loanId));

        // 2. Only an ACTIVE loan can be returned; a returned loan keeps its original return date.
        if (loan.getStatus() != LoanStatus.ACTIVE) {
            throw new LoanAlreadyReturnedException(loanId);
        }

        // 3. Mark it returned.
        RowCounts.requireExactlyOne(loanRepository.markReturned(loanId, businessDate(clock.instant())), "mark loan " + loanId + " returned");

        // 4. Put the copy back on the shelf (this UPDATE locks the book row).
        RowCounts.requireExactlyOne(bookRepository.incrementAvailableCopies(loan.getBookId()), "increment stock of book " + loan.getBookId());

        // 5. Build the response from a fresh read (the UPDATEs above cleared the persistence context).
        //    The row exists: we hold its lock.
        return toResponse(loanRepository.findById(loanId).orElseThrow());
    }

    @Transactional(readOnly = true)
    public LoanResponseV1 get(long id) {
        return loanRepository.findById(id)
                .map(LoansService::toResponse)
                .orElseThrow(() -> new LoanNotFoundException(id));
    }

    @Transactional(readOnly = true)
    public PageResponse<LoanResponseV1> list(Long memberId, LoanStatus status, Pageable pageable) {
        return PageResponse.from(loanRepository.search(memberId, status, pageable), LoansService::toResponse);
    }

    /** Lowest slot in 1..{@value LoansEntity#MAX_ACTIVE_LOANS} not in {@code occupiedSlots}; none free means the limit is reached. */
    static int firstFreeSlot(List<Integer> occupiedSlots) {
        for (int slot = 1; slot <= LoansEntity.MAX_ACTIVE_LOANS; slot++) {
            if (!occupiedSlots.contains(slot)) {
                return slot;
            }
        }
        throw new LoanLimitReachedException(LoansEntity.MAX_ACTIVE_LOANS);
    }

    /** The calendar date of {@code instant} in the business time zone (default Asia/Baku), whatever the clock's own zone is. */
    private LocalDate businessDate(Instant instant) {
        return LocalDate.ofInstant(instant, properties.businessZone());
    }

    static LoanResponseV1 toResponse(LoansEntity loan) {
        // getId() on a lazy proxy does not initialise it, so no extra SELECT for book/member.
        return new LoanResponseV1(loan.getId(), loan.getBook().getId(), loan.getMember().getId(), loan.getStatus(),
                loan.getBorrowDate(), loan.getReturnDate());
    }
}
