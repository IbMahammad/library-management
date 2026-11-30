package az.library.management.service;

import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.mapper.StockAdjustmentMapper;
import az.library.management.model.entity.BookEntity;
import az.library.management.model.entity.StockAdjustmentEntity;
import az.library.management.model.enums.StockAdjustmentType;
import az.library.management.model.request.StockAdjustmentRequest;
import az.library.management.model.response.PageResponse;
import az.library.management.model.response.StockAdjustmentResponse;
import az.library.management.repository.BookRepository;
import az.library.management.repository.StockAdjustmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;

/**
 * Adds or withdraws copies outside lending, each with a reason kept in the book's history. Withdrawal takes only
 * copies on the shelf, so the number of copies on loan never changes and returns stay possible.
 */
@Service
@RequiredArgsConstructor
public class StockAdjustmentService {

    private final BookRepository bookRepository;
    private final StockAdjustmentRepository adjustmentRepository;
    private final Clock clock;
    private final StockAdjustmentMapper stockAdjustmentMapper;

    @Transactional
    public StockAdjustmentResponse adjust(long bookId, StockAdjustmentRequest request) {
        // Locked: borrows, returns and other adjustments of this book wait, so we change the latest stock.
        BookEntity book = bookRepository.findByIdForUpdate(bookId)
                .orElseThrow(() -> new ApiException(ErrorCode.BOOK_NOT_FOUND));
        if (request.type() == StockAdjustmentType.ADD) {
            book.addCopies(request.copies());
        } else {
            book.withdrawCopies(request.copies());
        }
        StockAdjustmentEntity adjustment = new StockAdjustmentEntity(book, request.type(), request.copies(),
                request.reason().strip(), book.getTotalCopies(), book.getAvailableCopies(), clock.instant());
        return stockAdjustmentMapper.toResponse(adjustmentRepository.saveAndFlush(adjustment));
    }

    @Transactional(readOnly = true)
    public PageResponse<StockAdjustmentResponse> listForBook(long bookId, Pageable pageable) {
        if (!bookRepository.existsById(bookId)) {
            throw new ApiException(ErrorCode.BOOK_NOT_FOUND);
        }
        Pageable orderedById = PageResponse.orderedById(pageable);
        Page<StockAdjustmentEntity> page = adjustmentRepository.findByBookId(bookId, orderedById);
        return PageResponse.from(page, stockAdjustmentMapper::toResponse);
    }
}
