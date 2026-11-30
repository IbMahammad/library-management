package az.library.management.repository;

import az.library.management.model.entity.BookEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

/** Book persistence. */
public interface BookRepository extends JpaRepository<BookEntity, Long> {

    /**
     * Loads the book and locks its row until the transaction ends (on PostgreSQL: SELECT ... FOR NO KEY UPDATE).
     * Another transaction that wants to change the same book waits, then reads the new values.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from BookEntity b where b.id = :id")
    Optional<BookEntity> findByIdForUpdate(@Param("id") long id);

    /** All books, optionally only archived (true) or only not archived (false). */
    @Query("select b from BookEntity b where (:archived is null or b.archived = :archived)")
    Page<BookEntity> findAllFiltered(@Param("archived") Boolean archived, Pageable pageable);

    /** Case-insensitive "contains" search in title, ISBN and author names; lower() runs in PostgreSQL. */
    @Query(value = """
            select distinct b from BookEntity b left join b.authors a
            where (lower(b.title) like lower(concat('%', :query, '%'))
                   or lower(b.isbn) like lower(concat('%', :query, '%'))
                   or lower(a.fullName) like lower(concat('%', :query, '%')))
              and (:archived is null or b.archived = :archived)
            """,
            countQuery = """
            select count(distinct b) from BookEntity b left join b.authors a
            where (lower(b.title) like lower(concat('%', :query, '%'))
                   or lower(b.isbn) like lower(concat('%', :query, '%'))
                   or lower(a.fullName) like lower(concat('%', :query, '%')))
              and (:archived is null or b.archived = :archived)
            """)
    Page<BookEntity> search(@Param("query") String query, @Param("archived") Boolean archived, Pageable pageable);

    /** True when at least one book is linked to this author. */
    boolean existsByAuthorsId(long authorId);
}
