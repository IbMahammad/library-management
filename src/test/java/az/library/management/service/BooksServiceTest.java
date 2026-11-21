package az.library.management.service;

import az.library.management.model.response.BookResponseV1;
import az.library.management.model.request.BookCreateRequestV1;
import az.library.management.model.entity.BooksEntity;
import az.library.management.exceptions.ErrorCode;
import az.library.management.exceptions.ApiException;
import az.library.management.repository.BooksRepository;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * BooksService üçün unit test (Mockito ilə, verilənlər bazası olmadan). Kitab yaratma, təkrarlanan ISBN və
 * tapılmayan kitab hallarını yoxlayır.
 */
class BooksServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-16T10:00:00Z");
    private final BooksRepository repository = mock(BooksRepository.class);
    private final BooksService service = new BooksService(repository, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void newBookStartsWithAllCopiesAvailable() {
        when(repository.saveAndFlush(any(BooksEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        BookResponseV1 response = service.create(new BookCreateRequestV1(" Əli və Nino ", "Qurban Səid", "978-9952-34-1", 4));

        assertThat(response.totalCopies()).isEqualTo(4);
        assertThat(response.availableCopies()).isEqualTo(4);
        assertThat(response.title()).isEqualTo("Əli və Nino");
        assertThat(response.createdAt()).isEqualTo(NOW);
    }

    @Test
    void missingIsbnIsStoredAsNullAndSkipsTheDuplicateCheck() {
        when(repository.saveAndFlush(any(BooksEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        BookResponseV1 response = service.create(new BookCreateRequestV1("T", "A", null, 1));

        assertThat(response.isbn()).isNull();
        verify(repository, never()).existsByIsbn(any());
    }

    @Test
    void duplicateIsbnIs409WithoutInsert() {
        when(repository.existsByIsbn("978-0")).thenReturn(true);

        assertThatThrownBy(() -> service.create(new BookCreateRequestV1("T", "A", "978-0", 1)))
                .extracting(e -> ((ApiException) e).getErrorCode())
                .isEqualTo(ErrorCode.BOOK_ISBN_ALREADY_EXISTS);
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void raceOnTheNamedIsbnConstraintIsTranslatedTo409ButOtherViolationsAreNot() {
        when(repository.saveAndFlush(any(BooksEntity.class)))
                .thenThrow(new DataIntegrityViolationException("x", new ConstraintViolationException("v",
                        new SQLException("dup", "23505"), "uq_book_isbn")))
                .thenThrow(new DataIntegrityViolationException("x", new ConstraintViolationException("v",
                        new SQLException("chk", "23514"), "ck_book_available_copies")));

        assertThatThrownBy(() -> service.create(new BookCreateRequestV1("T", "A", "978-1", 1)))
                .extracting(e -> ((ApiException) e).getErrorCode())
                .isEqualTo(ErrorCode.BOOK_ISBN_ALREADY_EXISTS);
        assertThatThrownBy(() -> service.create(new BookCreateRequestV1("T", "A", "978-1", 1)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void unknownBookIs404() {
        when(repository.findById(7L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.get(7L))
                .extracting(e -> ((ApiException) e).getErrorCode())
                .isEqualTo(ErrorCode.BOOK_NOT_FOUND);
    }
}
