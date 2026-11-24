package az.library.management.repository;

import az.library.management.model.entity.BooksEntity;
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
 * Book persistence. Stock and the archived flag are changed ONLY by the guarded native UPDATEs below (the entity maps
 * those columns {@code updatable = false}); dirty checking writes only title, author and isbn.
 *
 * <p>The lock and modifying methods must run inside the caller's transaction: a row lock taken in autocommit mode is
 * released as soon as the statement ends.
 */
public interface BooksRepository extends JpaRepository<BooksEntity, Long> {

    /** Served by unique constraint/index {@code uq_book_isbn}. */
    boolean existsByIsbn(String isbn);

    boolean existsByIsbnAndIdNot(String isbn, Long id);

    /**
     * Locks the book row ({@code FOR NO KEY UPDATE}: blocks other stock writers and lockers, but not the
     * {@code FOR KEY SHARE} lock that inserting a referencing loan takes) and returns its latest committed state.
     * Empty when the book does not exist. Uses {@code pk_book}.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    @Query(value = """
            SELECT available_copies AS availableCopies, total_copies AS totalCopies, archived
            FROM book
            WHERE id = :id
            FOR NO KEY UPDATE
            """, nativeQuery = true)
    Optional<BookLockView> lockById(@Param("id") long id);

    /** Guarded relative decrement; returns 0 when no copy is available (or the book does not exist). */
    @Transactional(propagation = Propagation.MANDATORY)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE book
            SET available_copies = available_copies - 1
            WHERE id = :id AND available_copies > 0
            """, nativeQuery = true)
    int decrementAvailableCopies(@Param("id") long id);

    /** Guarded relative increment; returns 0 when every copy is already on the shelf (or the book does not exist). */
    @Transactional(propagation = Propagation.MANDATORY)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE book
            SET available_copies = available_copies + 1
            WHERE id = :id AND available_copies < total_copies
            """, nativeQuery = true)
    int incrementAvailableCopies(@Param("id") long id);

    /** Puts new copies on the shelf; returns 0 when the total would exceed {@code maxTotal}. */
    @Transactional(propagation = Propagation.MANDATORY)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE book
            SET total_copies = total_copies + :copies, available_copies = available_copies + :copies
            WHERE id = :id AND total_copies + :copies <= :maxTotal
            """, nativeQuery = true)
    int addCopies(@Param("id") long id, @Param("copies") int copies, @Param("maxTotal") int maxTotal);

    /** Takes copies off the shelf for good; returns 0 when fewer copies are available (borrowed ones stay). */
    @Transactional(propagation = Propagation.MANDATORY)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE book
            SET total_copies = total_copies - :copies, available_copies = available_copies - :copies
            WHERE id = :id AND available_copies >= :copies
            """, nativeQuery = true)
    int withdrawCopies(@Param("id") long id, @Param("copies") int copies);

    /** Returns 0 when the book does not exist. */
    @Transactional(propagation = Propagation.MANDATORY)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE book SET archived = :archived WHERE id = :id", nativeQuery = true)
    int setArchived(@Param("id") long id, @Param("archived") boolean archived);

    /** Returns 0 when the book does not exist. A book with history is rejected by the FK RESTRICT constraints. */
    @Transactional(propagation = Propagation.MANDATORY)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "DELETE FROM book WHERE id = :id", nativeQuery = true)
    int deleteBook(@Param("id") long id);

    /**
     * Pages books with optional filters ({@code null} = no filter). {@code text} is a lower-case LIKE pattern for title
     * and author; {@code isbnText} the same pattern without hyphens, matched against the ISBN without hyphens.
     */
    @Query("""
            select b from BooksEntity b
            where (:archived is null or b.archived = :archived)
              and (:text is null
                   or lower(b.title) like :text escape '\\'
                   or lower(b.author) like :text escape '\\'
                   or lower(replace(b.isbn, '-', '')) like :isbnText escape '\\')
            """)
    Page<BooksEntity> search(@Param("text") String text, @Param("isbnText") String isbnText,
                             @Param("archived") Boolean archived, Pageable pageable);
}
