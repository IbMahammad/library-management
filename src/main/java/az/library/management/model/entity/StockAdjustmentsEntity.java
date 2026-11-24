package az.library.management.model.entity;

import az.library.management.model.enums.StockAdjustmentType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Objects;

/**
 * One stock change made by the librarian, with its reason and the book's stock right after it. Mapped to table
 * {@code book_stock_adjustment} ({@code db/changelog/changes/V5__add_admin_features.yaml}). The log is append-only:
 * every column is insert-only and nothing updates or deletes a row.
 */
@Entity
@Table(name = "book_stock_adjustment")
public class StockAdjustmentsEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "book_id", nullable = false, updatable = false,
            foreignKey = @ForeignKey(name = "fk_book_stock_adjustment_book"))
    private BooksEntity book;

    @Enumerated(EnumType.STRING)
    @Column(name = "type", nullable = false, length = 16, updatable = false)
    private StockAdjustmentType type;

    @Column(name = "copies", nullable = false, updatable = false)
    private int copies;

    @Column(name = "reason", nullable = false, length = 500, updatable = false)
    private String reason;

    @Column(name = "total_copies_after", nullable = false, updatable = false)
    private int totalCopiesAfter;

    @Column(name = "available_copies_after", nullable = false, updatable = false)
    private int availableCopiesAfter;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** For JPA only. */
    protected StockAdjustmentsEntity() {
    }

    public StockAdjustmentsEntity(BooksEntity book, StockAdjustmentType type, int copies, String reason,
                                  int totalCopiesAfter, int availableCopiesAfter, Instant createdAt) {
        this.book = Objects.requireNonNull(book, "book");
        this.type = Objects.requireNonNull(type, "type");
        this.copies = copies;
        this.reason = Objects.requireNonNull(reason, "reason");
        this.totalCopiesAfter = totalCopiesAfter;
        this.availableCopiesAfter = availableCopiesAfter;
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
    }

    public Long getId() {
        return id;
    }

    public BooksEntity getBook() {
        return book;
    }

    public StockAdjustmentType getType() {
        return type;
    }

    public int getCopies() {
        return copies;
    }

    public String getReason() {
        return reason;
    }

    public int getTotalCopiesAfter() {
        return totalCopiesAfter;
    }

    public int getAvailableCopiesAfter() {
        return availableCopiesAfter;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
