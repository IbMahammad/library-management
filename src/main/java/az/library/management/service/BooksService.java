package az.library.management.service;

import az.library.management.exceptions.BookHasHistoryException;
import az.library.management.exceptions.BookIsbnAlreadyExistsException;
import az.library.management.exceptions.BookNotFoundException;
import az.library.management.model.entity.BooksEntity;
import az.library.management.model.request.BookCreateRequestV1;
import az.library.management.model.request.BookUpdateRequestV1;
import az.library.management.model.response.BookResponseV1;
import az.library.management.model.response.PageResponse;
import az.library.management.repository.BooksRepository;
import az.library.management.repository.LoansRepository;
import az.library.management.repository.StockAdjustmentsRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;

/**
 * Kitablar üçün biznes məntiqini saxlayan servis qatı: kitab yaradır, axtarır, metadata-nı dəyişir, arxivləyir və
 * tarixçəsi olmayan kitabı silir. Stok dəyişiklikləri {@link StockAdjustmentsService}-dədir.
 *
 * <p>Every administrative change locks the book row first (the same lock borrow, return and stock adjustments take),
 * so it never interleaves with a lending operation on the same book.
 */
@Service
public class BooksService {

    static final String ISBN_UNIQUE_CONSTRAINT = "uq_book_isbn";

    private final BooksRepository bookRepository;
    private final LoansRepository loanRepository;
    private final StockAdjustmentsRepository adjustmentRepository;
    private final Clock clock;

    public BooksService(BooksRepository bookRepository, LoansRepository loanRepository,
                        StockAdjustmentsRepository adjustmentRepository, Clock clock) {
        this.bookRepository = bookRepository;
        this.loanRepository = loanRepository;
        this.adjustmentRepository = adjustmentRepository;
        this.clock = clock;
    }

    /** Creates a book; availableCopies is server-owned and starts equal to totalCopies. */
    @Transactional
    public BookResponseV1 create(BookCreateRequestV1 request) {
        // Optional. Validation already guarantees the stored form (digits, hyphens, upper-case X, no spaces).
        String isbn = request.isbn();
        if (isbn != null && bookRepository.existsByIsbn(isbn)) {
            throw new BookIsbnAlreadyExistsException(isbn);
        }
        BooksEntity book = new BooksEntity(request.title().strip(), request.author().strip(), isbn, request.totalCopies(), clock.instant());
        return saveWithUniqueIsbn(book, isbn);
    }

    @Transactional(readOnly = true)
    public BookResponseV1 get(long id) {
        return bookRepository.findById(id)
                .map(BooksService::toResponse)
                .orElseThrow(() -> new BookNotFoundException(id));
    }

    /** {@code query} matches title, author or ISBN (ignoring hyphens); {@code null} filters are not applied. */
    @Transactional(readOnly = true)
    public PageResponse<BookResponseV1> search(String query, Boolean archived, Pageable pageable) {
        String text = LikePatterns.contains(query);
        String isbnText = text == null ? null : LikePatterns.contains(query.replace("-", ""));
        return PageResponse.from(bookRepository.search(text, isbnText, archived, pageable), BooksService::toResponse);
    }

    /** Replaces title, author and isbn. Stock and the archived flag are never written here. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BookResponseV1 update(long id, BookUpdateRequestV1 request) {
        bookRepository.lockById(id).orElseThrow(() -> new BookNotFoundException(id));
        String isbn = request.isbn();
        if (isbn != null && bookRepository.existsByIsbnAndIdNot(isbn, id)) {
            throw new BookIsbnAlreadyExistsException(isbn);
        }
        // Loaded only now, after the lock, so the entity is the latest committed version.
        BooksEntity book = bookRepository.findById(id).orElseThrow();
        book.changeDetails(request.title().strip(), request.author().strip(), isbn);
        return saveWithUniqueIsbn(book, isbn);
    }

    /** New loans of an archived book are refused; existing loans can still be returned. Repeating it is harmless. */
    @Transactional
    public BookResponseV1 archive(long id) {
        return setArchived(id, true);
    }

    @Transactional
    public BookResponseV1 reactivate(long id) {
        return setArchived(id, false);
    }

    /** Deletes a book created by mistake. A book with any loan or stock adjustment must be archived instead. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(long id) {
        // With the book locked, no borrow or stock adjustment of it can start, so the check stays true until commit.
        bookRepository.lockById(id).orElseThrow(() -> new BookNotFoundException(id));
        if (loanRepository.existsByBookId(id) || adjustmentRepository.existsByBookId(id)) {
            throw new BookHasHistoryException(id);
        }
        try {
            RowCounts.requireExactlyOne(bookRepository.deleteBook(id), "delete book " + id);
        } catch (DataIntegrityViolationException e) {
            // Backstop: the FK RESTRICT constraints reject the delete if history appeared despite the lock (only a
            // writer that skips the book lock could do that).
            if (ConstraintViolations.isReferencedRowViolation(e)) {
                throw new BookHasHistoryException(id);
            }
            throw e;
        }
    }

    private BookResponseV1 setArchived(long id, boolean archived) {
        // One UPDATE: it waits for any borrow holding the book's lock, and a borrow started later sees the new flag.
        if (bookRepository.setArchived(id, archived) == 0) {
            throw new BookNotFoundException(id);
        }
        return toResponse(bookRepository.findById(id).orElseThrow());
    }

    private BookResponseV1 saveWithUniqueIsbn(BooksEntity book, String isbn) {
        try {
            return toResponse(bookRepository.saveAndFlush(book));
        } catch (DataIntegrityViolationException e) {
            // A concurrent request won the race between the exists check and this write.
            if (ConstraintViolations.isViolationOf(e, ISBN_UNIQUE_CONSTRAINT)) {
                throw new BookIsbnAlreadyExistsException(isbn);
            }
            throw e;
        }
    }

    static BookResponseV1 toResponse(BooksEntity book) {
        return new BookResponseV1(book.getId(), book.getTitle(), book.getAuthor(), book.getIsbn(),
                book.getTotalCopies(), book.getAvailableCopies(), book.isArchived(), book.getCreatedAt());
    }
}
