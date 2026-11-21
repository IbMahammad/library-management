package az.library.management.model.entity;

import az.library.management.model.enums.LoanStatus;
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
import java.time.LocalDate;
import java.util.Objects;

/**
 * One borrowing of one book by one member. Mapped to table {@code loan} ({@code db/changelog/changes/V3__create_loan_table.yaml}).
 * Loan rows are history and are never deleted.
 *
 * <p><b>Every column is insert-only through JPA.</b> {@code status} and {@code returnDate} are mapped
 * {@code updatable = false}: the only state transition (ACTIVE &rarr; RETURNED) is the guarded native UPDATE
 * {@code LoansRepository.markReturned} ({@code ... WHERE id = :id AND status = 'ACTIVE'}), whose row count the service
 * verifies. Dirty checking of a stale managed instance can therefore never revert a return or rewrite its date.
 *
 * <p>Associations: two LAZY, non-optional {@code @ManyToOne}s, no inverse collections and no cascades (there is
 * nothing to cascade: books and members are never deleted, and loan history must survive). Reading
 * {@code getBook().getId()} / {@code getMember().getId()} does not initialise the proxies, so listing loans costs one
 * query per page (plus the count query).
 *
 * <p><b>Active slots.</b> Each ACTIVE loan occupies one of its member's numbered slots {@code 1..MAX_ACTIVE_LOANS}.
 * The partial unique index {@code uq_loan_member_active_slot (member_id, active_slot) WHERE status = 'ACTIVE'} makes a
 * 4th concurrent ACTIVE loan impossible at the database level. A RETURNED loan keeps its slot number as history.
 *
 * <p>Equality is object identity (no equals/hashCode override).
 */
@Entity
@Table(name = "loan")
public class LoansEntity {

    /** Member borrowing limit. Must equal the upper bound of {@code ck_loan_active_slot_range} in the schema. */
    public static final int MAX_ACTIVE_LOANS = 3;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "book_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_loan_book"))
    private BooksEntity book;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "member_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_loan_member"))
    private MembersEntity member;

    /** Changed only by {@code LoansRepository.markReturned}; see class Javadoc. */
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16, updatable = false)
    private LoanStatus status;

    /** Column is {@code smallint}; a {@code short} field keeps {@code ddl-auto=validate} type-exact. */
    @Column(name = "active_slot", nullable = false, updatable = false)
    private short activeSlot;

    @Column(name = "borrow_date", nullable = false, updatable = false)
    private LocalDate borrowDate;

    /** Changed only by {@code LoansRepository.markReturned}; see class Javadoc. */
    @Column(name = "return_date", updatable = false)
    private LocalDate returnDate;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** For JPA only. */
    protected LoansEntity() {
    }

    /** Creates a new ACTIVE loan occupying {@code activeSlot} (1..{@value #MAX_ACTIVE_LOANS}) of the member. */
    public LoansEntity(BooksEntity book, MembersEntity member, int activeSlot, LocalDate borrowDate, Instant createdAt) {
        if (activeSlot < 1 || activeSlot > MAX_ACTIVE_LOANS) {
            throw new IllegalArgumentException("activeSlot must be within 1.." + MAX_ACTIVE_LOANS + ": " + activeSlot);
        }
        this.book = Objects.requireNonNull(book, "book");
        this.member = Objects.requireNonNull(member, "member");
        this.activeSlot = (short) activeSlot;
        this.borrowDate = Objects.requireNonNull(borrowDate, "borrowDate");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
        this.status = LoanStatus.ACTIVE;
        this.returnDate = null;
    }

    public Long getId() {
        return id;
    }

    public BooksEntity getBook() {
        return book;
    }

    public MembersEntity getMember() {
        return member;
    }

    public LoanStatus getStatus() {
        return status;
    }

    public int getActiveSlot() {
        return activeSlot;
    }

    public LocalDate getBorrowDate() {
        return borrowDate;
    }

    public LocalDate getReturnDate() {
        return returnDate;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
