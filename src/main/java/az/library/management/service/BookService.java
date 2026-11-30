package az.library.management.service;

import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.model.entity.AuthorEntity;
import az.library.management.model.entity.BookEntity;
import az.library.management.model.request.BookCreateRequest;
import az.library.management.model.request.BookUpdateRequest;
import az.library.management.model.response.BookResponse;
import az.library.management.model.response.PageResponse;
import az.library.management.repository.AuthorRepository;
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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Catalogue administration: create, search, edit, archive and delete books. Every change that reads before writing
 * locks the book row first (the same lock lending takes), so it never interleaves with a borrow or return of that book.
 *
 * <p>A duplicate ISBN is rejected by the unique constraint {@code uq_book_isbn}; GlobalExceptionHandler maps it to
 * 409 BOOK_ISBN_ALREADY_EXISTS. That also covers two requests racing for the same ISBN.
 *
 * <p>Authors are referenced by id. Before a book is linked to them they are locked {@code FOR KEY SHARE}, so an author
 * cannot be deleted halfway through (see AuthorRepository and AuthorService.delete).
 */
@Service
@RequiredArgsConstructor
public class BookService {

    private final BookRepository bookRepository;
    private final AuthorRepository authorRepository;
    private final LoanRepository loanRepository;
    private final StockAdjustmentRepository adjustmentRepository;
    private final Clock clock;

    @Transactional
    public BookResponse create(BookCreateRequest request) {
        Set<AuthorEntity> authors = findAndLockAuthors(request.authorIds());
        BookEntity book = new BookEntity(request.title().strip(), authors, request.isbn(), request.totalCopies(),
                clock.instant());
        return toResponse(bookRepository.saveAndFlush(book));
    }

    @Transactional(readOnly = true)
    public BookResponse get(long id, CurrentUser user) {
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
    public PageResponse<BookResponse> search(String query, Boolean archived, CurrentUser user, Pageable pageable) {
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
    public BookResponse update(long id, BookUpdateRequest request) {
        bookRepository.lockById(id).orElseThrow(() -> new ApiException(ErrorCode.BOOK_NOT_FOUND));
        Set<AuthorEntity> authors = findAndLockAuthors(request.authorIds());
        // Loaded after the lock, so this is the latest version. Dirty checking writes only title and isbn, and only
        // the book_author rows that really changed.
        BookEntity book = bookRepository.findById(id).orElseThrow();
        book.changeDetails(request.title().strip(), request.isbn());
        book.replaceAuthors(authors);
        return toResponse(bookRepository.saveAndFlush(book));
    }

    @Transactional
    public BookResponse archive(long id) {
        return setArchived(id, true);
    }

    @Transactional
    public BookResponse reactivate(long id) {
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

    private BookResponse setArchived(long id, boolean archived) {
        // One UPDATE: it waits for a borrow holding the book's lock, and a later borrow sees the new flag.
        if (bookRepository.setArchived(id, archived) == 0) {
            throw new ApiException(ErrorCode.BOOK_NOT_FOUND);
        }
        return toResponse(bookRepository.findById(id).orElseThrow());
    }

    /**
     * Loads the requested authors, or fails with 404 AUTHOR_NOT_FOUND if any id does not exist. {@code authorIds} is a
     * Set, so a duplicate id in the request has already collapsed into one.
     */
    private Set<AuthorEntity> findAndLockAuthors(Set<Long> authorIds) {
        // Lock first, then load: once locked, an author cannot be deleted until this transaction ends.
        List<Long> existingIds = authorRepository.lockExistingIds(authorIds);
        if (existingIds.size() != authorIds.size()) {
            throw new ApiException(ErrorCode.AUTHOR_NOT_FOUND);
        }
        return new HashSet<>(authorRepository.findAllById(existingIds));
    }

    /** Must run inside the transaction: reading the lazy authors needs the open persistence context. */
    static BookResponse toResponse(BookEntity book) {
        // Sorted by id so the JSON order is stable (a Set has no order of its own).
        List<AuthorEntity> sortedAuthors = new ArrayList<>(book.getAuthors());
        sortedAuthors.sort(Comparator.comparing(AuthorEntity::getId));
        List<BookResponse.BookAuthor> authors = new ArrayList<>();
        for (AuthorEntity author : sortedAuthors) {
            authors.add(new BookResponse.BookAuthor(author.getId(), author.getFullName()));
        }
        return new BookResponse(book.getId(), book.getTitle(), authors, book.getIsbn(),
                book.getTotalCopies(), book.getAvailableCopies(), book.isArchived(), book.getCreatedAt());
    }
}
