package az.library.management.model.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.Collections;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

/**
 * A catalogue entry (table {@code book}). Stock and the archived flag are mapped {@code updatable = false}: they change
 * only through the guarded native UPDATEs in BookRepository, so saving a stale entity can never overwrite them.
 *
 * <p>Authors are linked through the join table {@code book_author}. The set is loaded lazily; when a page of books is
 * mapped, Hibernate loads the authors of many books in one query ({@code default_batch_fetch_size}), not one per book.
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

    // A Set (not a List) because a pair (book, author) can exist only once; it matches the composite primary key and
    // lets Hibernate insert/delete only the changed rows of book_author instead of rewriting all of them.
    @ManyToMany(fetch = FetchType.LAZY)
    @JoinTable(name = "book_author",
            joinColumns = @JoinColumn(name = "book_id"),
            inverseJoinColumns = @JoinColumn(name = "author_id"))
    private Set<AuthorEntity> authors = new HashSet<>();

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
    public BookEntity(String title, Set<AuthorEntity> authors, String isbn, int totalCopies, Instant createdAt) {
        this.title = Objects.requireNonNull(title, "title");
        replaceAuthors(authors);
        this.isbn = isbn;
        this.totalCopies = totalCopies;
        this.availableCopies = totalCopies;
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
    }

    /** Replaces the editable metadata; authors, stock and the archived flag are not touched. */
    public void changeDetails(String title, String isbn) {
        this.title = Objects.requireNonNull(title, "title");
        this.isbn = isbn;
    }

    /**
     * Replaces the authors of the book. The database cannot express "at least one row in book_author", so this method
     * is the place that guarantees every book keeps at least one author.
     */
    public void replaceAuthors(Set<AuthorEntity> newAuthors) {
        Objects.requireNonNull(newAuthors, "authors");
        if (newAuthors.isEmpty()) {
            throw new IllegalArgumentException("A book needs at least one author");
        }
        // Clear and refill the same collection: Hibernate tracks this instance, so it can compute which links changed.
        authors.clear();
        authors.addAll(newAuthors);
    }

    /** Read-only view: authors change only through {@link #replaceAuthors(Set)}. */
    public Set<AuthorEntity> getAuthors() {
        return Collections.unmodifiableSet(authors);
    }
}
