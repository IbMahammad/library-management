package az.library.management.repository;

import az.library.management.model.projection.LoanLockView;
import az.library.management.model.entity.LoansEntity;
import az.library.management.model.enums.LoanStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Loan persistence. The lock, slot and modifying methods must run inside the caller's transaction, and
 * {@link #findActiveSlots} only after the member lock is held.
 */
public interface LoansRepository extends JpaRepository<LoansEntity, Long> {

    /**
     * Locks the loan row and returns its latest committed state; empty when the loan does not exist. Filters by id
     * ONLY: a status filter would turn a lost return race into "not found" instead of "already returned".
     * Uses {@code pk_loan}.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    @Query(value = """
            SELECT book_id AS bookId, status
            FROM loan
            WHERE id = :id
            FOR NO KEY UPDATE
            """, nativeQuery = true)
    Optional<LoanLockView> lockById(@Param("id") long id);

    /**
     * Slot numbers (1..3) currently held by the member's ACTIVE loans. A plain read, no lock.
     *
     * <p>{@code status = 'ACTIVE'} is a literal on purpose: it matches the predicate of the partial index
     * {@code uq_loan_member_active_slot}, so every query plan can use that index (a bound parameter could not).
     * {@code active_slot} is {@code smallint}; the cast makes the elements {@link Integer}, not {@link Short}.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    @Query(value = """
            SELECT CAST(active_slot AS integer)
            FROM loan
            WHERE member_id = :memberId AND status = 'ACTIVE'
            """, nativeQuery = true)
    List<Integer> findActiveSlots(@Param("memberId") long memberId);

    /** Any loan, ACTIVE or RETURNED: loan history. Served by {@code ix_loan_book_id}. */
    boolean existsByBookId(long bookId);

    /** Any loan, ACTIVE or RETURNED: loan history. Served by {@code ix_loan_member_id_id}. */
    boolean existsByMemberId(long memberId);

    /** Guarded ACTIVE to RETURNED transition; returns 0 when the loan is not ACTIVE (or does not exist). */
    @Transactional(propagation = Propagation.MANDATORY)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE loan
            SET status = 'RETURNED', return_date = :returnDate
            WHERE id = :id AND status = 'ACTIVE'
            """, nativeQuery = true)
    int markReturned(@Param("id") long id, @Param("returnDate") LocalDate returnDate);

    /**
     * Pages loans with optional filters ({@code null} = no filter). Selects only {@code loan} columns; book and member
     * stay uninitialised proxies, so mapping {@code getBook().getId()} / {@code getMember().getId()} issues no further
     * queries. Indexes: {@code ix_loan_member_id_id} (member filter), {@code uq_loan_member_active_slot} (ACTIVE
     * filter), {@code pk_loan} (no filter / RETURNED only).
     */
    @Query(value = """
            select l from LoansEntity l
            where (:memberId is null or l.member.id = :memberId)
              and (:status is null or l.status = :status)
            """,
            countQuery = """
            select count(l) from LoansEntity l
            where (:memberId is null or l.member.id = :memberId)
              and (:status is null or l.status = :status)
            """)
    Page<LoansEntity> search(@Param("memberId") Long memberId, @Param("status") LoanStatus status, Pageable pageable);
}
