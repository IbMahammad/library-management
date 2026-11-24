package az.library.management.model.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Objects;

/**
 * A catalogue entry with server-owned stock. Mapped to table {@code book} (schema owned by Liquibase,
 * {@code db/changelog/changes/V1__create_book_table.yaml}).
 *
 * <p><b>Stock is never written through this entity.</b> {@code totalCopies} and {@code availableCopies} are mapped
 * {@code updatable = false}: they are written once by the INSERT and afterwards only by the guarded relative native
 * UPDATEs in {@code BooksRepository} ({@code available_copies = available_copies -/+ 1 WHERE ... guard}). A stale managed
 * {@code BooksEntity} instance can therefore never overwrite a concurrently changed stock value through dirty checking, and
 * there is exactly one stock-mutation mechanism to reason about.
 *
 * <p>The same holds for {@code archived}: it changes only through {@code BooksRepository.setArchived}, so saving edited
 * metadata can never undo an archive. Only {@code title}, {@code author} and {@code isbn} are written by dirty checking
 * ({@link #changeDetails}).
 *
 * <p>Equality is object identity (no equals/hashCode override): entities are never mixed across persistence contexts
 * or put into hash-based collections before being persisted.
 */
@Entity
@Table(name = "book")
public class BooksEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "title", nullable = false, length = 255)
    private String title;

    @Column(name = "author", nullable = false, length = 255)
    private String author;

    /** Optional; unique when present (constraint {@code uq_book_isbn}). */
    @Column(name = "isbn", length = 17)
    private String isbn;

    /** Written only on INSERT; see class Javadoc. */
    @Column(name = "total_copies", nullable = false, updatable = false)
    private int totalCopies;

    /** Written only on INSERT, then only by guarded native UPDATEs; see class Javadoc. */
    @Column(name = "available_copies", nullable = false, updatable = false)
    private int availableCopies;

    /** Written only on INSERT (false), then only by {@code BooksRepository.setArchived}; see class Javadoc. */
    @Column(name = "archived", nullable = false, updatable = false)
    private boolean archived;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** For JPA only. */
    protected BooksEntity() {
    }

    /** Creates a new book whose copies are all available. */
    public BooksEntity(String title, String author, String isbn, int totalCopies, Instant createdAt) {
        this.title = Objects.requireNonNull(title, "title");
        this.author = Objects.requireNonNull(author, "author");
        this.isbn = isbn;
        this.totalCopies = totalCopies;
        this.availableCopies = totalCopies;
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
    }

    public Long getId() {
        return id;
    }

    public String getTitle() {
        return title;
    }

    public String getAuthor() {
        return author;
    }

    public String getIsbn() {
        return isbn;
    }

    public int getTotalCopies() {
        return totalCopies;
    }

    public int getAvailableCopies() {
        return availableCopies;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public boolean isArchived() {
        return archived;
    }

    /** Replaces the editable metadata. Stock and the archived flag are not touched. */
    public void changeDetails(String title, String author, String isbn) {
        this.title = Objects.requireNonNull(title, "title");
        this.author = Objects.requireNonNull(author, "author");
        this.isbn = isbn;
    }
}
