package az.library.management.model.entity;

import az.library.management.model.enums.StockAdjustmentType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.Objects;

/**
 * One stock change made by the librarian, with its reason and the book's stock right after it (table
 * {@code book_stock_adjustment}). The log is append-only: nothing updates or deletes a row.
 */
@Entity
@Table(name = "book_stock_adjustment")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class StockAdjustmentEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "book_id", nullable = false, updatable = false)
    private BookEntity book;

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

    public StockAdjustmentEntity(BookEntity book, StockAdjustmentType type, int copies, String reason,
                                 int totalCopiesAfter, int availableCopiesAfter, Instant createdAt) {
        this.book = Objects.requireNonNull(book, "book");
        this.type = Objects.requireNonNull(type, "type");
        this.copies = copies;
        this.reason = Objects.requireNonNull(reason, "reason");
        this.totalCopiesAfter = totalCopiesAfter;
        this.availableCopiesAfter = availableCopiesAfter;
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
    }
}
