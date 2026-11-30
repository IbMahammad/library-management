package az.library.management.service;

import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.model.entity.AuthorEntity;
import az.library.management.model.request.AuthorCreateRequest;
import az.library.management.model.request.AuthorUpdateRequest;
import az.library.management.model.response.AuthorResponse;
import az.library.management.repository.AuthorRepository;
import az.library.management.repository.BookRepository;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Unit test for AuthorService with mocked repositories. */
class AuthorServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-16T10:00:00Z");
    private static final long ID = 3L;
    private final AuthorRepository authorRepository = mock(AuthorRepository.class);
    private final BookRepository bookRepository = mock(BookRepository.class);
    private final AuthorService service = new AuthorService(authorRepository, bookRepository,
            Clock.fixed(NOW, ZoneOffset.UTC));

    private static ErrorCode codeOf(Throwable e) {
        return ((ApiException) e).getErrorCode();
    }

    @Test
    void createStripsTheNameButKeepsItsCase() {
        when(authorRepository.saveAndFlush(any(AuthorEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        AuthorResponse response = service.create(new AuthorCreateRequest("  İlyas Əfəndiyev "));

        // Not lower-cased: case-insensitive uniqueness is the database index's job (uq_author_full_name).
        ArgumentCaptor<AuthorEntity> saved = ArgumentCaptor.forClass(AuthorEntity.class);
        verify(authorRepository).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getFullName()).isEqualTo("İlyas Əfəndiyev");
        assertThat(response.fullName()).isEqualTo("İlyas Əfəndiyev");
        assertThat(response.createdAt()).isEqualTo(NOW);
    }

    @Test
    void unknownAuthorIs404() {
        when(authorRepository.findById(ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.get(ID))
                .extracting(AuthorServiceTest::codeOf)
                .isEqualTo(ErrorCode.AUTHOR_NOT_FOUND);
    }

    @Test
    void searchWithQueryUsesTheEscapedLowerCasePattern() {
        PageRequest pageable = PageRequest.of(0, 20, Sort.by("id"));
        when(authorRepository.searchByText(any(), any())).thenReturn(new PageImpl<>(List.of(), pageable, 0));

        service.search("  Ilyas_ ", pageable);

        verify(authorRepository).searchByText("%ilyas\\_%", pageable);
        verify(authorRepository, never()).findAll(pageable);
    }

    @Test
    void searchWithoutQueryListsEveryAuthor() {
        PageRequest pageable = PageRequest.of(0, 20, Sort.by("id"));
        when(authorRepository.findAll(pageable)).thenReturn(new PageImpl<>(List.of(), pageable, 0));

        service.search("  ", pageable);

        verify(authorRepository).findAll(pageable);
        verify(authorRepository, never()).searchByText(any(), any());
    }

    @Nested
    class Rename {

        @Test
        void locksBeforeLoadingAndStoresTheStrippedName() {
            AuthorEntity stored = new AuthorEntity("Old Name", NOW);
            when(authorRepository.lockById(ID)).thenReturn(Optional.of(ID));
            when(authorRepository.findById(ID)).thenReturn(Optional.of(stored));
            when(authorRepository.saveAndFlush(stored)).thenReturn(stored);

            AuthorResponse response = service.update(ID, new AuthorUpdateRequest(" New Name "));

            InOrder order = inOrder(authorRepository);
            order.verify(authorRepository).lockById(ID);
            order.verify(authorRepository).findById(ID);
            order.verify(authorRepository).saveAndFlush(stored);
            assertThat(response.fullName()).isEqualTo("New Name");
        }

        @Test
        void unknownAuthorIs404WithoutAnyFurtherQuery() {
            when(authorRepository.lockById(ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.update(ID, new AuthorUpdateRequest("X")))
                    .extracting(AuthorServiceTest::codeOf)
                    .isEqualTo(ErrorCode.AUTHOR_NOT_FOUND);
            verify(authorRepository, never()).findById(anyLong());
            verify(authorRepository, never()).saveAndFlush(any());
        }
    }

    @Nested
    class Delete {

        @Test
        void authorWithoutBooksIsDeletedAfterTheLock() {
            when(authorRepository.lockById(ID)).thenReturn(Optional.of(ID));
            when(authorRepository.deleteAuthor(ID)).thenReturn(1);

            service.delete(ID);

            InOrder order = inOrder(authorRepository, bookRepository);
            order.verify(authorRepository).lockById(ID);
            order.verify(bookRepository).existsByAuthorsId(ID);
            order.verify(authorRepository).deleteAuthor(ID);
        }

        @Test
        void authorWithBooksIs409AndNotDeleted() {
            when(authorRepository.lockById(ID)).thenReturn(Optional.of(ID));
            when(bookRepository.existsByAuthorsId(ID)).thenReturn(true);

            assertThatThrownBy(() -> service.delete(ID))
                    .extracting(AuthorServiceTest::codeOf)
                    .isEqualTo(ErrorCode.AUTHOR_HAS_BOOKS);
            verify(authorRepository, never()).deleteAuthor(anyLong());
        }

        @Test
        void unknownAuthorIs404WithoutBookCheckOrDelete() {
            when(authorRepository.lockById(ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.delete(ID))
                    .extracting(AuthorServiceTest::codeOf)
                    .isEqualTo(ErrorCode.AUTHOR_NOT_FOUND);
            verify(bookRepository, never()).existsByAuthorsId(anyLong());
            verify(authorRepository, never()).deleteAuthor(anyLong());
        }

        @Test
        void ignoredDeleteCountIsAnInvariantBreachNotABusinessError() {
            when(authorRepository.lockById(ID)).thenReturn(Optional.of(ID));
            when(authorRepository.deleteAuthor(ID)).thenReturn(0);

            assertThatThrownBy(() -> service.delete(ID))
                    .isInstanceOf(IllegalStateException.class)
                    .isNotInstanceOf(ApiException.class);
        }
    }
}
