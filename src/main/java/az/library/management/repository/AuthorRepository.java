package az.library.management.repository;

import az.library.management.model.entity.AuthorEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Author persistence. Lock and modifying methods must run inside the caller's transaction ({@code MANDATORY}).
 *
 * <p>Why two different lock strengths: inserting a {@code book_author} row makes PostgreSQL take {@code FOR KEY SHARE}
 * on the referenced author (the foreign-key check). {@code FOR KEY SHARE} conflicts only with {@code FOR UPDATE} (and
 * with DELETE), not with {@code FOR NO KEY UPDATE}. So deleting an author must lock with {@code FOR UPDATE} to really
 * wait for, and be waited for by, a book that is being linked to that author.
 */
public interface AuthorRepository extends JpaRepository<AuthorEntity, Long> {

    /**
     * Locks the author row with {@code FOR UPDATE} and returns its id (empty when it does not exist). While it is held,
     * no book can be linked to this author: {@link #lockExistingIds} and the foreign-key check of a new
     * {@code book_author} row wait for it.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    @Query(value = "SELECT id FROM author WHERE id = :id FOR UPDATE", nativeQuery = true)
    Optional<Long> lockById(@Param("id") long id);

    /**
     * Locks the given authors with {@code FOR KEY SHARE} (the same lock the foreign-key check takes) and returns the ids
     * that exist. Taken BEFORE a book is linked to them, so a concurrent author delete either waits for the book's
     * transaction or has already removed the row, which is then simply missing from the result (404, not a 500).
     * Ordered by id so all transactions lock in the same order.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    @Query(value = "SELECT id FROM author WHERE id IN (:ids) ORDER BY id FOR KEY SHARE", nativeQuery = true)
    List<Long> lockExistingIds(@Param("ids") Collection<Long> ids);

    @Transactional(propagation = Propagation.MANDATORY)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "DELETE FROM author WHERE id = :id", nativeQuery = true)
    int deleteAuthor(@Param("id") long id);

    /**
     * Name search ({@code text}: lower-case LIKE pattern). The condition is written exactly like the trigram index
     * expression {@code ix_author_full_name_trgm} in 007-author.yaml, so PostgreSQL can use that index.
     */
    String TEXT_SEARCH_SQL = """
            SELECT * FROM author a
            WHERE lower(a.full_name) LIKE :text ESCAPE '\\'
            """;

    @Query(value = TEXT_SEARCH_SQL, countQuery = "SELECT count(*) FROM (" + TEXT_SEARCH_SQL + ") matches", nativeQuery = true)
    Page<AuthorEntity> searchByText(@Param("text") String text, Pageable pageable);
}
