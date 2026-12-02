package az.library.management.service;

import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.mapper.BookMapper;
import az.library.management.model.entity.AuthorEntity;
import az.library.management.model.entity.BookEntity;
import az.library.management.model.request.BookCreateRequest;
import az.library.management.model.request.BookPatchRequest;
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
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Catalogue administration: create, search, edit, archive and delete books. Edit, archive, reactivate and delete load
 * the book with {@code findByIdForUpdate} (the same lock lending takes). Hibernate writes every column of a changed entity, so
 * without the lock an edit could write back an old stock value over a concurrent borrow.
 *
 * <p>A duplicate ISBN is rejected by the unique constraint {@code uq_book_isbn}; GlobalExceptionHandler maps it to
 * 409 BOOK_ISBN_ALREADY_EXISTS. That also covers two requests racing for the same ISBN.
 */
@Service
@RequiredArgsConstructor
public class BookService {

    private final BookRepository bookRepository;
    private final AuthorRepository authorRepository;
    private final LoanRepository loanRepository;
    private final StockAdjustmentRepository adjustmentRepository;
    private final Clock clock;
    private final BookMapper bookMapper;

    @Transactional
    public BookResponse create(BookCreateRequest request) {
        Set<AuthorEntity> authors = findAuthors(request.authorIds());
        BookEntity book = new BookEntity(request.title().strip(), authors, request.isbn(), request.totalCopies(),
                clock.instant());
        return bookMapper.toResponse(bookRepository.saveAndFlush(book));
    }

    @Transactional(readOnly = true)
    public BookResponse get(long id, CurrentUser user) {
        // Book and authors in one query (the mapper reads the authors).
        BookEntity book = bookRepository.findWithAuthorsById(id)
                .orElseThrow(() -> new ApiException(ErrorCode.BOOK_NOT_FOUND));
        // Members only see the catalogue that can be borrowed: an archived book does not exist for them.
        if (book.isArchived() && !user.isLibrarian()) {
            throw new ApiException(ErrorCode.BOOK_NOT_FOUND);
        }
        return bookMapper.toResponse(book);
    }

    /**
     * {@code query} matches title, author or ISBN; a blank query lists every book. Members always get only books that
     * are not archived.
     */
    @Transactional(readOnly = true)
    public PageResponse<BookResponse> search(String query, Boolean archived, CurrentUser user, Pageable pageable) {
        if (!user.isLibrarian()) {
            archived = false;
        }
        Page<BookEntity> page;
        if (query == null || query.isBlank()) {
            page = bookRepository.findAllFiltered(archived, PageResponse.orderedById(pageable));
        } else {
            page = bookRepository.search(query.strip(), archived, PageResponse.orderedById(pageable));
        }
        return PageResponse.from(page, bookMapper::toResponse);
    }

    @Transactional
    public BookResponse update(long id, BookUpdateRequest request) {
        BookEntity book = lockBook(id);
        Set<AuthorEntity> authors = findAuthors(request.authorIds());
        book.changeDetails(request.title().strip(), request.isbn());
        book.replaceAuthors(authors);
        return bookMapper.toResponse(bookRepository.saveAndFlush(book));
    }

    /**
     * Changes only the fields that are not null in the request (see {@link BookPatchRequest}). Same lock, author check
     * and ISBN rule as {@link #update}; stock and the archived flag are never touched.
     */
    @Transactional
    public BookResponse patch(long id, BookPatchRequest request) {
        BookEntity book = lockBook(id);
        // Authors first: an unknown author id fails before anything is changed.
        if (request.authorIds() != null) {
            book.replaceAuthors(findAuthors(request.authorIds()));
        }
        String title = book.getTitle();
        if (request.title() != null) {
            title = request.title().strip();
        }
        String isbn = book.getIsbn();
        if (request.isbn() != null) {
            isbn = request.isbn();
        }
        book.changeDetails(title, isbn);
        return bookMapper.toResponse(bookRepository.saveAndFlush(book));
    }

    @Transactional
    public BookResponse archive(long id) {
        BookEntity book = lockBook(id);
        book.archive();
        return bookMapper.toResponse(bookRepository.saveAndFlush(book));
    }

    @Transactional
    public BookResponse reactivate(long id) {
        BookEntity book = lockBook(id);
        book.reactivate();
        return bookMapper.toResponse(bookRepository.saveAndFlush(book));
    }

    /**
     * Only a book without loans or stock adjustments can be deleted; otherwise it must be archived. If a loan is
     * created at the same moment, the foreign key fk_loan_book stops the delete and the client still gets 409.
     * The row is locked first: when the same book is deleted twice at once (a double click), the second request waits,
     * then finds no book and answers 404 (without the lock its DELETE would hit 0 rows and give 500).
     */
    @Transactional
    public void delete(long id) {
        BookEntity book = lockBook(id);
        if (loanRepository.existsByBookId(id) || adjustmentRepository.existsByBookId(id)) {
            throw new ApiException(ErrorCode.BOOK_HAS_HISTORY);
        }
        bookRepository.delete(book);
        // Flush now, so a foreign-key error is raised inside this method and not later during the commit.
        bookRepository.flush();
    }

    private BookEntity lockBook(long id) {
        return bookRepository.findByIdForUpdate(id).orElseThrow(() -> new ApiException(ErrorCode.BOOK_NOT_FOUND));
    }

    /**
     * Loads the requested authors, or fails with 404 AUTHOR_NOT_FOUND if any id does not exist. {@code authorIds} is a
     * Set, so a duplicate id in the request has already collapsed into one.
     */
    private Set<AuthorEntity> findAuthors(Set<Long> authorIds) {
        List<AuthorEntity> authors = authorRepository.findAllById(authorIds);
        if (authors.size() != authorIds.size()) {
            throw new ApiException(ErrorCode.AUTHOR_NOT_FOUND);
        }
        return new HashSet<>(authors);
    }
}
