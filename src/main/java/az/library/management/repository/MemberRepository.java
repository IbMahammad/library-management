package az.library.management.repository;

import az.library.management.model.entity.MemberEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

/** Member persistence. */
public interface MemberRepository extends JpaRepository<MemberEntity, Long> {

    /**
     * Loads the member and locks the row until the transaction ends (on PostgreSQL: SELECT ... FOR NO KEY UPDATE).
     * Borrows of the same member therefore run one after another.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from MemberEntity m where m.id = :id")
    Optional<MemberEntity> findByIdForUpdate(@Param("id") long id);

    /** All members, optionally only active (true) or only inactive (false). */
    @Query("select m from MemberEntity m where (:active is null or m.active = :active)")
    Page<MemberEntity> findAllFiltered(@Param("active") Boolean active, Pageable pageable);

    /** Case-insensitive "contains" search in full name and e-mail; lower() runs in PostgreSQL. */
    @Query("""
            select m from MemberEntity m
            where (lower(m.fullName) like lower(concat('%', :query, '%'))
                   or lower(m.email) like lower(concat('%', :query, '%')))
              and (:active is null or m.active = :active)
            """)
    Page<MemberEntity> search(@Param("query") String query, @Param("active") Boolean active, Pageable pageable);
}
