package az.library.management.repository;

import az.library.management.model.entity.BookEntity;
import az.library.management.model.projection.BookLockView;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/**
 * Book persistence. Stock and the archived flag change ONLY through the guarded native UPDATEs below; each returns
 * the number of changed rows, which the service checks.
 *
 * <p>Lock and modifying methods are {@code MANDATORY}: outside a transaction a row lock would be released as soon as
 * the statement ends, so calling them without one is a bug and fails fast.
 */
public interface BookRepository extends JpaRepository<BookEntity, Long> {

    /**
     * Locks the book row and returns its latest committed values (empty when it does not exist). Filters by id only and
     * returns a projection, never an entity, so the values come from the locked row and not from a cached object.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    @Query(value = """
            SELECT available_copies AS availableCopies, total_copies AS totalCopies, archived
            FROM book
            WHERE id = :id
            FOR NO KEY UPDATE
            """, nativeQuery = true)
    Optional<BookLockView> lockById(@Param("id") long id);

    @Transactional(propagation = Propagation.MANDATORY)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE book SET available_copies = available_copies - 1 WHERE id = :id AND available_copies > 0",
            nativeQuery = true)
    int decrementAvailableCopies(@Param("id") long id);

    @Transactional(propagation = Propagation.MANDATORY)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE book SET available_copies = available_copies + 1 WHERE id = :id AND available_copies < total_copies",
            nativeQuery = true)
    int incrementAvailableCopies(@Param("id") long id);

    @Transactional(propagation = Propagation.MANDATORY)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE book
            SET total_copies = total_copies + :copies, available_copies = available_copies + :copies
            WHERE id = :id AND total_copies + :copies <= :maxTotal
            """, nativeQuery = true)
    int addCopies(@Param("id") long id, @Param("copies") int copies, @Param("maxTotal") int maxTotal);

    @Transactional(propagation = Propagation.MANDATORY)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE book
            SET total_copies = total_copies - :copies, available_copies = available_copies - :copies
            WHERE id = :id AND available_copies >= :copies
            """, nativeQuery = true)
    int withdrawCopies(@Param("id") long id, @Param("copies") int copies);

    @Transactional(propagation = Propagation.MANDATORY)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE book SET archived = :archived WHERE id = :id", nativeQuery = true)
    int setArchived(@Param("id") long id, @Param("archived") boolean archived);

    @Transactional(propagation = Propagation.MANDATORY)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "DELETE FROM book WHERE id = :id", nativeQuery = true)
    int deleteBook(@Param("id") long id);

    /**
     * Text search ({@code text}: lower-case LIKE pattern, {@code isbnText}: the same without hyphens). Each condition is
     * written exactly like a trigram index expression (006-indexes.yaml, and ix_author_full_name_trgm in
     * 007-author.yaml), so PostgreSQL can use those indexes.
     *
     * <p>Two halves joined by UNION: books whose title or ISBN matches, and books with a matching author. The author
     * half is an EXISTS subquery, not a JOIN, so a book with two matching authors is still one row; UNION removes a
     * book that matches in both halves. Why not one WHERE with "... OR EXISTS (...)": PostgreSQL cannot put a subquery
     * into the same bitmap index scan as the other conditions, so it would read the whole book table and the title and
     * ISBN indexes would never be used (SchemaIT checks the plan).
     */
    String TEXT_SEARCH_SQL = """
            SELECT * FROM (
                SELECT * FROM book b
                WHERE lower(b.title) LIKE :text ESCAPE '\\'
                   OR lower(replace(b.isbn, '-', '')) LIKE :isbnText ESCAPE '\\'
                UNION
                SELECT * FROM book b
                WHERE EXISTS (SELECT 1
                              FROM book_author ba
                              JOIN author a ON a.id = ba.author_id
                              WHERE ba.book_id = b.id AND lower(a.full_name) LIKE :text ESCAPE '\\')
            ) b
            WHERE (CAST(:archived AS boolean) IS NULL OR b.archived = :archived)
            """;

    @Query(value = TEXT_SEARCH_SQL, countQuery = "SELECT count(*) FROM (" + TEXT_SEARCH_SQL + ") matches", nativeQuery = true)
    Page<BookEntity> searchByText(@Param("text") String text, @Param("isbnText") String isbnText,
                                  @Param("archived") Boolean archived, Pageable pageable);

    /** True when at least one book is linked to this author (served by ix_book_author_author_id). */
    boolean existsByAuthorsId(long authorId);

    /** All books, optionally only archived (true) or only not archived (false). */
    @Query("select b from BookEntity b where (:archived is null or b.archived = :archived)")
    Page<BookEntity> findAllFiltered(@Param("archived") Boolean archived, Pageable pageable);
}
