package az.library.management.service;

import az.library.management.model.response.BookResponseV1;
import az.library.management.model.request.BookCreateRequestV1;
import az.library.management.model.response.PageResponse;
import az.library.management.model.entity.BooksEntity;
import az.library.management.exceptions.BookIsbnAlreadyExistsException;
import az.library.management.exceptions.BookNotFoundException;
import az.library.management.repository.BooksRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;

/**
 * Kitablar üçün biznes məntiqini saxlayan servis qatı: kitab yaradır, id ilə tapır və siyahını qaytarır. Eyni ISBN
 * ikinci dəfə əlavə olunanda 409 xətası verir.
 */
@Service
public class BooksService {

    static final String ISBN_UNIQUE_CONSTRAINT = "uq_book_isbn";

    private final BooksRepository bookRepository;
    private final Clock clock;

    public BooksService(BooksRepository bookRepository, Clock clock) {
        this.bookRepository = bookRepository;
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
        try {
            return toResponse(bookRepository.saveAndFlush(book));
        } catch (DataIntegrityViolationException e) {
            // A concurrent insert won the race between existsByIsbn and the INSERT.
            if (ConstraintViolations.isViolationOf(e, ISBN_UNIQUE_CONSTRAINT)) {
                throw new BookIsbnAlreadyExistsException(isbn);
            }
            throw e;
        }
    }

    @Transactional(readOnly = true)
    public BookResponseV1 get(long id) {
        return bookRepository.findById(id)
                .map(BooksService::toResponse)
                .orElseThrow(() -> new BookNotFoundException(id));
    }

    @Transactional(readOnly = true)
    public PageResponse<BookResponseV1> list(Pageable pageable) {
        return PageResponse.from(bookRepository.findAll(pageable), BooksService::toResponse);
    }

    static BookResponseV1 toResponse(BooksEntity book) {
        return new BookResponseV1(book.getId(), book.getTitle(), book.getAuthor(), book.getIsbn(),
                book.getTotalCopies(), book.getAvailableCopies(), book.getCreatedAt());
    }
}
