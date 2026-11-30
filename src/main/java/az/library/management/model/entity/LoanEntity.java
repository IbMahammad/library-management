package az.library.management.model.entity;

import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.model.enums.LoanStatus;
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
import java.time.LocalDate;
import java.util.Objects;

/**
 * One borrowing of one book by one member (table {@code loan}); rows are history and never deleted. The only change
 * after creation is ACTIVE to RETURNED, through {@link #markReturned(LocalDate)}.
 */
@Entity
@Table(name = "loan")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class LoanEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    // LAZY: getBook().getId() reads the foreign key without loading the book.
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "book_id", nullable = false, updatable = false)
    private BookEntity book;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "member_id", nullable = false, updatable = false)
    private MemberEntity member;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    private LoanStatus status;

    @Column(name = "borrow_date", nullable = false, updatable = false)
    private LocalDate borrowDate;

    @Column(name = "due_date", nullable = false, updatable = false)
    private LocalDate dueDate;

    @Column(name = "return_date")
    private LocalDate returnDate;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** A new ACTIVE loan. */
    public LoanEntity(BookEntity book, MemberEntity member, LocalDate borrowDate, LocalDate dueDate, Instant createdAt) {
        this.book = Objects.requireNonNull(book, "book");
        this.member = Objects.requireNonNull(member, "member");
        this.borrowDate = Objects.requireNonNull(borrowDate, "borrowDate");
        this.dueDate = Objects.requireNonNull(dueDate, "dueDate");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
        this.status = LoanStatus.ACTIVE;
    }

    /** Only an ACTIVE loan can be returned; a returned loan keeps its first return date. */
    public void markReturned(LocalDate returnDate) {
        if (status != LoanStatus.ACTIVE) {
            throw new ApiException(ErrorCode.LOAN_ALREADY_RETURNED);
        }
        this.status = LoanStatus.RETURNED;
        this.returnDate = Objects.requireNonNull(returnDate, "returnDate");
    }
}
