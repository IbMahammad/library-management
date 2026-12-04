package az.library.management.repository;

import az.library.management.model.entity.LoanEntity;
import az.library.management.model.enums.LoanStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Optional;

/** Loan persistence. */
public interface LoanRepository extends JpaRepository<LoanEntity, Long> {

    /** Loads the loan and locks its row, so two returns of the same loan run one after another. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select l from LoanEntity l where l.id = :id")
    Optional<LoanEntity> findByIdForUpdate(@Param("id") long id);

    @Query("""
            select count(l) from LoanEntity l
            where l.member.id = :memberId and l.status = az.library.management.model.enums.LoanStatus.ACTIVE
            """)
    long countActiveLoans(@Param("memberId") long memberId);

    /** True when the member already holds this book in a loan with the given status (used with ACTIVE). */
    boolean existsByMemberIdAndBookIdAndStatus(long memberId, long bookId, LoanStatus status);

    /** True when the member has a loan with the given status due before {@code date} (ACTIVE + today = overdue). */
    boolean existsByMemberIdAndStatusAndDueDateBefore(long memberId, LoanStatus status, LocalDate date);

    boolean existsByBookId(long bookId);

    boolean existsByMemberId(long memberId);

    /** null = no filter; {@code dueBefore} keeps only ACTIVE loans due before that date (overdue loans). */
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
