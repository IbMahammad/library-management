package az.library.management.mapper;

import az.library.management.model.entity.AuthorEntity;
import az.library.management.model.entity.BookEntity;
import az.library.management.model.response.BookResponse;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Turns a book entity into the JSON response. */
@Component
public class BookMapper {

    /** Call it inside the transaction: reading the lazy authors needs the open persistence context. */
    public BookResponse toResponse(BookEntity book) {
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
