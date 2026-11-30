package az.library.management.service;

import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.mapper.AuthorMapper;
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
    private final AuthorMapper authorMapper;

    @Transactional
    public AuthorResponse create(AuthorCreateRequest request) {
        AuthorEntity author = new AuthorEntity(request.fullName().strip(), clock.instant());
        return authorMapper.toResponse(authorRepository.saveAndFlush(author));
    }

    @Transactional(readOnly = true)
    public AuthorResponse get(long id) {
        return authorMapper.toResponse(findAuthor(id));
    }

    /** {@code query} matches the full name (case-insensitive "contains"); a null or blank query lists every author. */
    @Transactional(readOnly = true)
    public PageResponse<AuthorResponse> search(String query, Pageable pageable) {
        Page<AuthorEntity> page;
        if (query == null || query.isBlank()) {
            page = authorRepository.findAll(PageResponse.orderedById(pageable));
        } else {
            page = authorRepository.search(query.strip(), PageResponse.orderedById(pageable));
        }
        return PageResponse.from(page, authorMapper::toResponse);
    }

    @Transactional
    public AuthorResponse update(long id, AuthorUpdateRequest request) {
        AuthorEntity author = findAuthor(id);
        author.changeDetails(request.fullName().strip());
        return authorMapper.toResponse(authorRepository.saveAndFlush(author));
    }

    /**
     * Only an author without books can be deleted; otherwise the author must first be removed from those books. If a
     * book is linked at the same moment, the foreign key fk_book_author_author stops the delete (still 409). The row is
     * locked first, so a second delete of the same author at the same moment waits and then answers 404 instead of 500.
     */
    @Transactional
    public void delete(long id) {
        AuthorEntity author = authorRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ApiException(ErrorCode.AUTHOR_NOT_FOUND));
        if (bookRepository.existsByAuthorsId(id)) {
            throw new ApiException(ErrorCode.AUTHOR_HAS_BOOKS);
        }
        authorRepository.delete(author);
        // Flush now, so a foreign-key error is raised inside this method and not later during the commit.
        authorRepository.flush();
    }

    private AuthorEntity findAuthor(long id) {
        return authorRepository.findById(id).orElseThrow(() -> new ApiException(ErrorCode.AUTHOR_NOT_FOUND));
    }
}
