package az.library.management.repository;

import az.library.management.model.entity.AuthorEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

/** Author persistence. */
public interface AuthorRepository extends JpaRepository<AuthorEntity, Long> {

    /**
     * Loads the author and locks its row until the transaction ends (on PostgreSQL: SELECT ... FOR NO KEY UPDATE).
     * A second delete of the same author waits, then finds nothing.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from AuthorEntity a where a.id = :id")
    Optional<AuthorEntity> findByIdForUpdate(@Param("id") long id);

    /** Case-insensitive "contains" search in the full name; lower() runs in PostgreSQL. */
    @Query("select a from AuthorEntity a where lower(a.fullName) like lower(concat('%', :query, '%'))")
    Page<AuthorEntity> search(@Param("query") String query, Pageable pageable);
}
