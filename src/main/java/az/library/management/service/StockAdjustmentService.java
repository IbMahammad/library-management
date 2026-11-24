package az.library.management.service;

import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.model.entity.StockAdjustmentEntity;
import az.library.management.model.enums.StockAdjustmentType;
import az.library.management.model.projection.BookLockView;
import az.library.management.model.request.StockAdjustmentRequestV1;
import az.library.management.model.response.PageResponse;
import az.library.management.model.response.StockAdjustmentResponseV1;
import az.library.management.repository.BookRepository;
import az.library.management.repository.StockAdjustmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;

/**
 * Adds or withdraws copies outside lending, each with a reason kept in the book's history. Withdrawal takes only
 * copies on the shelf, so the number of copies on loan never changes and returns stay possible.
 */
@Service
@RequiredArgsConstructor
public class StockAdjustmentService {

    /** Same limit as BookCreateRequestV1.totalCopies and the message error.TOTAL_COPIES_LIMIT_EXCEEDED. */
    static final int MAX_TOTAL_COPIES = 10_000;

    private final BookRepository bookRepository;
    private final StockAdjustmentRepository adjustmentRepository;
    private final Clock clock;

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public StockAdjustmentResponseV1 adjust(long bookId, StockAdjustmentRequestV1 request) {
        // 1. Lock the book: borrows, returns and other adjustments of it wait, so the checks below stay true.
        BookLockView book = bookRepository.lockById(bookId)
                .orElseThrow(() -> new ApiException(ErrorCode.BOOK_NOT_FOUND));
        int copies = request.copies();

        // 2. Check the rule, then change both stock columns in one guarded UPDATE.
        int change;
        if (request.type() == StockAdjustmentType.ADD) {
            if (book.getTotalCopies() + copies > MAX_TOTAL_COPIES) {
                throw new ApiException(ErrorCode.TOTAL_COPIES_LIMIT_EXCEEDED);
            }
            RowCounts.requireExactlyOne(bookRepository.addCopies(bookId, copies, MAX_TOTAL_COPIES), "add copies to book " + bookId);
            change = copies;
        } else {
            if (book.getAvailableCopies() < copies) {
                throw new ApiException(ErrorCode.NOT_ENOUGH_AVAILABLE_COPIES);
            }
            RowCounts.requireExactlyOne(bookRepository.withdrawCopies(bookId, copies), "withdraw copies of book " + bookId);
            change = -copies;
        }

        // 3. Record it. With the lock held, the new stock is exactly the locked values plus the change.
        StockAdjustmentEntity adjustment = new StockAdjustmentEntity(bookRepository.getReferenceById(bookId),
                request.type(), copies, request.reason().strip(),
                book.getTotalCopies() + change, book.getAvailableCopies() + change, clock.instant());
        return toResponse(adjustmentRepository.saveAndFlush(adjustment));
    }

    @Transactional(readOnly = true)
    public PageResponse<StockAdjustmentResponseV1> listForBook(long bookId, Pageable pageable) {
        if (!bookRepository.existsById(bookId)) {
            throw new ApiException(ErrorCode.BOOK_NOT_FOUND);
        }
        return PageResponse.from(adjustmentRepository.findByBookId(bookId, pageable), StockAdjustmentService::toResponse);
    }

    static StockAdjustmentResponseV1 toResponse(StockAdjustmentEntity adjustment) {
        return new StockAdjustmentResponseV1(adjustment.getId(), adjustment.getBook().getId(), adjustment.getType(),
                adjustment.getCopies(), adjustment.getReason(), adjustment.getTotalCopiesAfter(),
                adjustment.getAvailableCopiesAfter(), adjustment.getCreatedAt());
    }
}
