package az.library.management.service;

import az.library.management.exceptions.BookNotFoundException;
import az.library.management.exceptions.NotEnoughAvailableCopiesException;
import az.library.management.exceptions.TotalCopiesLimitExceededException;
import az.library.management.model.entity.StockAdjustmentsEntity;
import az.library.management.model.enums.StockAdjustmentType;
import az.library.management.model.projection.BookLockView;
import az.library.management.model.request.StockAdjustmentRequestV1;
import az.library.management.model.response.PageResponse;
import az.library.management.model.response.StockAdjustmentResponseV1;
import az.library.management.repository.BooksRepository;
import az.library.management.repository.StockAdjustmentsRepository;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;

/**
 * Stock changes made by the librarian outside lending: adding new copies and withdrawing copies from the shelf, each
 * with a reason kept in the book's adjustment history.
 *
 * <p>Withdrawal touches only copies on the shelf, so {@code totalCopies - availableCopies} (the copies on loan) never
 * changes and returns stay possible. A copy lost while borrowed is not handled here.
 */
@Service
public class StockAdjustmentsService {

    /**
     * Upper bound for a book's total copies. Keep it equal to the {@code @Max} of {@code BookCreateRequestV1.totalCopies}
     * (and the message {@code error.TOTAL_COPIES_LIMIT_EXCEEDED}); annotations need their own literal.
     */
    static final int MAX_TOTAL_COPIES = 10_000;

    private final BooksRepository bookRepository;
    private final StockAdjustmentsRepository adjustmentRepository;
    private final Clock clock;

    public StockAdjustmentsService(BooksRepository bookRepository, StockAdjustmentsRepository adjustmentRepository,
                                   Clock clock) {
        this.bookRepository = bookRepository;
        this.adjustmentRepository = adjustmentRepository;
        this.clock = clock;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public StockAdjustmentResponseV1 adjust(long bookId, StockAdjustmentRequestV1 request) {
        // 1. Lock the book: borrows, returns and other adjustments of it wait, so the checks below stay true.
        BookLockView book = bookRepository.lockById(bookId)
                .orElseThrow(() -> new BookNotFoundException(bookId));
        int copies = request.copies();

        // 2. Check the rule, then change both stock columns in one guarded UPDATE.
        int sign;
        if (request.type() == StockAdjustmentType.ADD) {
            if (book.getTotalCopies() + copies > MAX_TOTAL_COPIES) {
                throw new TotalCopiesLimitExceededException(bookId);
            }
            RowCounts.requireExactlyOne(bookRepository.addCopies(bookId, copies, MAX_TOTAL_COPIES), "add copies to book " + bookId);
            sign = 1;
        } else {
            if (book.getAvailableCopies() < copies) {
                throw new NotEnoughAvailableCopiesException(bookId);
            }
            RowCounts.requireExactlyOne(bookRepository.withdrawCopies(bookId, copies), "withdraw copies of book " + bookId);
            sign = -1;
        }

        // 3. Record it. With the lock held, the stock after the change is exactly the locked values plus the change.
        StockAdjustmentsEntity adjustment = new StockAdjustmentsEntity(bookRepository.getReferenceById(bookId),
                request.type(), copies, request.reason().strip(),
                book.getTotalCopies() + sign * copies, book.getAvailableCopies() + sign * copies, clock.instant());
        return toResponse(adjustmentRepository.saveAndFlush(adjustment));
    }

    @Transactional(readOnly = true)
    public PageResponse<StockAdjustmentResponseV1> listForBook(long bookId, Pageable pageable) {
        if (!bookRepository.existsById(bookId)) {
            throw new BookNotFoundException(bookId);
        }
        return PageResponse.from(adjustmentRepository.findByBookId(bookId, pageable), StockAdjustmentsService::toResponse);
    }

    static StockAdjustmentResponseV1 toResponse(StockAdjustmentsEntity adjustment) {
        // getId() on a lazy proxy does not initialise it, so no extra SELECT for the book.
        return new StockAdjustmentResponseV1(adjustment.getId(), adjustment.getBook().getId(), adjustment.getType(),
                adjustment.getCopies(), adjustment.getReason(), adjustment.getTotalCopiesAfter(),
                adjustment.getAvailableCopiesAfter(), adjustment.getCreatedAt());
    }
}
