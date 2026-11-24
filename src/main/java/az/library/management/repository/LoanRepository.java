package az.library.management.repository;

import az.library.management.model.entity.LoanEntity;
import az.library.management.model.enums.LoanStatus;
import az.library.management.model.projection.LoanLockView;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.Optional;

/** Loan persistence. Lock, count and modifying methods must run inside the caller's transaction ({@code MANDATORY}). */
public interface LoanRepository extends JpaRepository<LoanEntity, Long> {

    /**
     * Locks the loan row and returns its latest committed state. Filters by id ONLY: a status filter would turn a lost
     * return race into "not found" instead of "already returned".
     */
    @Transactional(propagation = Propagation.MANDATORY)
    @Query(value = "SELECT book_id AS bookId, member_id AS memberId, status FROM loan WHERE id = :id FOR NO KEY UPDATE", nativeQuery = true)
    Optional<LoanLockView> lockById(@Param("id") long id);

    /**
     * The member's ACTIVE loans. Call it only after locking the member: it is then a new statement with a fresh
     * snapshot (READ COMMITTED), so it sees every borrow and return that committed while we waited for the lock.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    @Query(value = "SELECT count(*) FROM loan WHERE member_id = :memberId AND status = 'ACTIVE'", nativeQuery = true)
    long countActiveLoans(@Param("memberId") long memberId);

    boolean existsByBookId(long bookId);

    boolean existsByMemberId(long memberId);

    @Transactional(propagation = Propagation.MANDATORY)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE loan SET status = 'RETURNED', return_date = :returnDate WHERE id = :id AND status = 'ACTIVE'",
            nativeQuery = true)
    int markReturned(@Param("id") long id, @Param("returnDate") LocalDate returnDate);

    /**
     * null = no filter; {@code dueBefore} keeps only ACTIVE loans due before that date (overdue loans). Book and member
     * stay unloaded proxies, so a page costs one query (plus the count).
     */
    @Query("""
            select l from LoanEntity l
            where (:memberId is null or l.member.id = :memberId)
              and (:status is null or l.status = :status)
              and (cast(:dueBefore as LocalDate) is null
                   or (l.status = az.library.management.model.enums.LoanStatus.ACTIVE and l.dueDate < :dueBefore))
            """)
    Page<LoanEntity> search(@Param("memberId") Long memberId, @Param("status") LoanStatus status,
                            @Param("dueBefore") LocalDate dueBefore, Pageable pageable);
}
