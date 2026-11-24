package az.library.management.service;

import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.model.entity.BookEntity;
import az.library.management.model.request.BookCreateRequestV1;
import az.library.management.model.request.BookUpdateRequestV1;
import az.library.management.model.response.BookResponseV1;
import az.library.management.model.response.PageResponse;
import az.library.management.repository.BookRepository;
import az.library.management.repository.LoanRepository;
import az.library.management.repository.StockAdjustmentRepository;
import az.library.management.security.CurrentUser;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;

/**
 * Catalogue administration: create, search, edit, archive and delete books. Every change that reads before writing
 * locks the book row first (the same lock lending takes), so it never interleaves with a borrow or return of that book.
 *
 * <p>A duplicate ISBN is rejected by the unique constraint {@code uq_book_isbn}; GlobalExceptionHandler maps it to
 * 409 BOOK_ISBN_ALREADY_EXISTS. That also covers two requests racing for the same ISBN.
 */
@Service
@RequiredArgsConstructor
public class BookService {

    private final BookRepository bookRepository;
    private final LoanRepository loanRepository;
    private final StockAdjustmentRepository adjustmentRepository;
    private final Clock clock;

    @Transactional
    public BookResponseV1 create(BookCreateRequestV1 request) {
        BookEntity book = new BookEntity(request.title().strip(), request.author().strip(), request.isbn(),
                request.totalCopies(), clock.instant());
        return toResponse(bookRepository.saveAndFlush(book));
    }

    @Transactional(readOnly = true)
    public BookResponseV1 get(long id, CurrentUser user) {
        return bookRepository.findById(id)
                // Members only see the catalogue that can be borrowed: an archived book does not exist for them.
                .filter(book -> user.isLibrarian() || !book.isArchived())
                .map(BookService::toResponse)
                .orElseThrow(() -> new ApiException(ErrorCode.BOOK_NOT_FOUND));
    }

    /**
     * {@code query} matches title, author or ISBN (hyphens ignored); null filters are not applied. Members always get
     * only books that are not archived.
     */
    @Transactional(readOnly = true)
    public PageResponse<BookResponseV1> search(String query, Boolean archived, CurrentUser user, Pageable pageable) {
        if (!user.isLibrarian()) {
            archived = false;
        }
        String text = LikePatterns.contains(query);
        Page<BookEntity> page = text == null
                ? bookRepository.findAllFiltered(archived, pageable)
                : bookRepository.searchByText(text, LikePatterns.contains(query.replace("-", "")), archived, pageable);
        return PageResponse.from(page, BookService::toResponse);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BookResponseV1 update(long id, BookUpdateRequestV1 request) {
        bookRepository.lockById(id).orElseThrow(() -> new ApiException(ErrorCode.BOOK_NOT_FOUND));
        // Loaded after the lock, so this is the latest version. Dirty checking writes only title, author and isbn.
        BookEntity book = bookRepository.findById(id).orElseThrow();
        book.changeDetails(request.title().strip(), request.author().strip(), request.isbn());
        return toResponse(bookRepository.saveAndFlush(book));
    }

    @Transactional
    public BookResponseV1 archive(long id) {
        return setArchived(id, true);
    }

    @Transactional
    public BookResponseV1 reactivate(long id) {
        return setArchived(id, false);
    }

    /** Only a book without loans or stock adjustments can be deleted; otherwise it must be archived. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(long id) {
        // While we hold the lock no borrow or adjustment of this book can start, so the check stays true.
        bookRepository.lockById(id).orElseThrow(() -> new ApiException(ErrorCode.BOOK_NOT_FOUND));
        if (loanRepository.existsByBookId(id) || adjustmentRepository.existsByBookId(id)) {
            throw new ApiException(ErrorCode.BOOK_HAS_HISTORY);
        }
        RowCounts.requireExactlyOne(bookRepository.deleteBook(id), "delete book " + id);
    }

    private BookResponseV1 setArchived(long id, boolean archived) {
        // One UPDATE: it waits for a borrow holding the book's lock, and a later borrow sees the new flag.
        if (bookRepository.setArchived(id, archived) == 0) {
            throw new ApiException(ErrorCode.BOOK_NOT_FOUND);
        }
        return toResponse(bookRepository.findById(id).orElseThrow());
    }

    static BookResponseV1 toResponse(BookEntity book) {
        return new BookResponseV1(book.getId(), book.getTitle(), book.getAuthor(), book.getIsbn(),
                book.getTotalCopies(), book.getAvailableCopies(), book.isArchived(), book.getCreatedAt());
    }
}
