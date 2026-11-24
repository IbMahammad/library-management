package az.library.management.model.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.Objects;

/**
 * A catalogue entry (table {@code book}). Stock and the archived flag are mapped {@code updatable = false}: they change
 * only through the guarded native UPDATEs in BookRepository, so saving a stale entity can never overwrite them.
 */
@Entity
@Table(name = "book")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class BookEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "title", nullable = false, length = 255)
    private String title;

    @Column(name = "author", nullable = false, length = 255)
    private String author;

    @Column(name = "isbn", length = 17)
    private String isbn;

    @Column(name = "total_copies", nullable = false, updatable = false)
    private int totalCopies;

    @Column(name = "available_copies", nullable = false, updatable = false)
    private int availableCopies;

    @Column(name = "archived", nullable = false, updatable = false)
    private boolean archived;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** A new book starts with every copy on the shelf. */
    public BookEntity(String title, String author, String isbn, int totalCopies, Instant createdAt) {
        this.title = Objects.requireNonNull(title, "title");
        this.author = Objects.requireNonNull(author, "author");
        this.isbn = isbn;
        this.totalCopies = totalCopies;
        this.availableCopies = totalCopies;
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
    }

    /** Replaces the editable metadata; stock and the archived flag are not touched. */
    public void changeDetails(String title, String author, String isbn) {
        this.title = Objects.requireNonNull(title, "title");
        this.author = Objects.requireNonNull(author, "author");
        this.isbn = isbn;
    }
}
