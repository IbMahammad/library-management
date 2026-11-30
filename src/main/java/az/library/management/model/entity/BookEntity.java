package az.library.management.model.entity;

import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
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
 * A catalogue entry (table {@code book}). Stock and the archived flag change only through the methods below, which
 * check the rules themselves. Services load the book with {@code BookRepository.findByIdForUpdate} before calling
 * them, so the values are the latest ones and dirty checking writes them back safely.
 *
 * <p>Authors are linked through the join table {@code book_author}. The set is loaded lazily; when a page of books is
 * mapped, Hibernate loads the authors of many books in one query ({@code default_batch_fetch_size}), not one per book.
 */
@Entity
@Table(name = "book")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class BookEntity {

    /** The most copies one book may have; also the largest number of copies in one request. */
    public static final int MAX_TOTAL_COPIES = 10_000;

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

    @Column(name = "total_copies", nullable = false)
    private int totalCopies;

    @Column(name = "available_copies", nullable = false)
    private int availableCopies;

    @Column(name = "archived", nullable = false)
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

    /** True when at least one copy is on the shelf. */
    public boolean isAvailable() {
        return availableCopies > 0;
    }

    /** A member borrows a copy: one copy leaves the shelf. */
    public void takeOneCopy() {
        if (!isAvailable()) {
            throw new ApiException(ErrorCode.BOOK_UNAVAILABLE);
        }
        availableCopies--;
    }

    /** A borrowed copy comes back to the shelf. */
    public void returnOneCopy() {
        if (availableCopies >= totalCopies) {
            throw new IllegalStateException("Book " + id + " has no copy on loan to return");
        }
        availableCopies++;
    }

    /** New copies are put on the shelf: total and available both go up. */
    public void addCopies(int copies) {
        if (totalCopies + copies > MAX_TOTAL_COPIES) {
            throw new ApiException(ErrorCode.TOTAL_COPIES_LIMIT_EXCEEDED);
        }
        totalCopies += copies;
        availableCopies += copies;
    }

    /** Copies on the shelf leave the collection (damaged, lost); copies on loan cannot be withdrawn. */
    public void withdrawCopies(int copies) {
        if (availableCopies < copies) {
            throw new ApiException(ErrorCode.NOT_ENOUGH_AVAILABLE_COPIES);
        }
        totalCopies -= copies;
        availableCopies -= copies;
    }

    /** An archived book cannot be borrowed and members do not see it; its open loans can still be returned. */
    public void archive() {
        archived = true;
    }

    public void reactivate() {
        archived = false;
    }

    /** Read-only view: authors change only through {@link #replaceAuthors(Set)}. */
    public Set<AuthorEntity> getAuthors() {
        return Collections.unmodifiableSet(authors);
    }
}
