package az.library.management.repository;

import az.library.management.model.entity.BookEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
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

    /**
     * Read-only single-book load for GET /api/books/{id}: the book and its authors come in ONE query (left join), not
     * two. Only for one book: on a paged list Hibernate would page in memory, so lists keep the batch fetch. Never used
     * to change a book: changes go through {@link #findByIdForUpdate}, which keeps its row lock.
     */
    @EntityGraph(attributePaths = "authors")
    Optional<BookEntity> findWithAuthorsById(long id);

    /** All books, optionally only archived (true) or only not archived (false). */
    @Query("select b from BookEntity b where (:archived is null or b.archived = :archived)")
    Page<BookEntity> findAllFiltered(@Param("archived") Boolean archived, Pageable pageable);

    /**
     * Case-insensitive "contains" search in title, ISBN and author names; lower() runs in PostgreSQL.
     * The author part is a subquery ("the ids of books that have a matching author"), not a join: there are no
     * duplicate rows to remove with DISTINCT, and PostgreSQL no longer joins every book with every author (about 4x
     * faster on 100 000 books). The trigram index ix_author_full_name_trgm finds the matching authors quickly.
     */
    @Query(value = """
            select b from BookEntity b
            where (lower(b.title) like lower(concat('%', :query, '%'))
                   or lower(b.isbn) like lower(concat('%', :query, '%'))
                   or b.id in (select ab.id from BookEntity ab join ab.authors a
                               where lower(a.fullName) like lower(concat('%', :query, '%'))))
              and (:archived is null or b.archived = :archived)
            """,
            countQuery = """
            select count(b) from BookEntity b
            where (lower(b.title) like lower(concat('%', :query, '%'))
                   or lower(b.isbn) like lower(concat('%', :query, '%'))
                   or b.id in (select ab.id from BookEntity ab join ab.authors a
                               where lower(a.fullName) like lower(concat('%', :query, '%'))))
              and (:archived is null or b.archived = :archived)
            """)
    Page<BookEntity> search(@Param("query") String query, @Param("archived") Boolean archived, Pageable pageable);

    /** True when at least one book is linked to this author. */
    boolean existsByAuthorsId(long authorId);
}
