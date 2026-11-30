package az.library.management.service;

import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.model.entity.AuthorEntity;
import az.library.management.model.request.AuthorCreateRequest;
import az.library.management.model.request.AuthorUpdateRequest;
import az.library.management.model.response.AuthorResponse;
import az.library.management.model.response.PageResponse;
import az.library.management.repository.AuthorRepository;
import az.library.management.repository.BookRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;

/**
 * Author administration: create, search, rename and delete authors.
 *
 * <p>Names are stored as entered (only stripped) and are NOT lower-cased here. The unique index
 * {@code uq_author_full_name} on {@code lower(full_name)} makes them unique case-insensitively, using PostgreSQL's
 * lower-casing (Java's can differ, e.g. for the Azerbaijani "İ"). GlobalExceptionHandler maps a violation to
 * 409 AUTHOR_ALREADY_EXISTS, which also covers two requests racing for the same name.
 */
@Service
@RequiredArgsConstructor
public class AuthorService {

    private final AuthorRepository authorRepository;
    private final BookRepository bookRepository;
    private final Clock clock;

    @Transactional
    public AuthorResponse create(AuthorCreateRequest request) {
        AuthorEntity author = new AuthorEntity(request.fullName().strip(), clock.instant());
        return toResponse(authorRepository.saveAndFlush(author));
    }

    @Transactional(readOnly = true)
    public AuthorResponse get(long id) {
        return authorRepository.findById(id)
                .map(AuthorService::toResponse)
                .orElseThrow(() -> new ApiException(ErrorCode.AUTHOR_NOT_FOUND));
    }

    /** {@code query} matches the full name (case-insensitive "contains"); a null or blank query lists every author. */
    @Transactional(readOnly = true)
    public PageResponse<AuthorResponse> search(String query, Pageable pageable) {
        String text = LikePatterns.contains(query);
        Page<AuthorEntity> page;
        if (text == null) {
            page = authorRepository.findAll(pageable);
        } else {
            page = authorRepository.searchByText(text, pageable);
        }
        return PageResponse.from(page, AuthorService::toResponse);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AuthorResponse update(long id, AuthorUpdateRequest request) {
        authorRepository.lockById(id).orElseThrow(() -> new ApiException(ErrorCode.AUTHOR_NOT_FOUND));
        // Loaded after the lock, so this is the latest version. Dirty checking writes only the name.
        AuthorEntity author = authorRepository.findById(id).orElseThrow();
        author.changeDetails(request.fullName().strip());
        return toResponse(authorRepository.saveAndFlush(author));
    }

    /** Only an author without books can be deleted; otherwise the author must first be removed from those books. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(long id) {
        // FOR UPDATE: while we hold it, no book can be linked to this author (BookService locks the authors it links
        // FOR KEY SHARE, which waits for us), so the check below stays true until we commit.
        authorRepository.lockById(id).orElseThrow(() -> new ApiException(ErrorCode.AUTHOR_NOT_FOUND));
        if (bookRepository.existsByAuthorsId(id)) {
            throw new ApiException(ErrorCode.AUTHOR_HAS_BOOKS);
        }
        RowCounts.requireExactlyOne(authorRepository.deleteAuthor(id), "delete author " + id);
    }

    static AuthorResponse toResponse(AuthorEntity author) {
        return new AuthorResponse(author.getId(), author.getFullName(), author.getCreatedAt());
    }
}
