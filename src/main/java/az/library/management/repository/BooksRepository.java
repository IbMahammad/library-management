package az.library.management.repository;

import az.library.management.model.entity.BooksEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

/**
 * Book persistence. Stock is changed ONLY by {@link #decrementAvailableCopies} / {@link #incrementAvailableCopies}
 * (the entity maps the stock columns {@code updatable = false}).
 *
 * <p>The lock and modifying methods must run inside the caller's transaction: a row lock taken in autocommit mode is
 * released as soon as the statement ends.
 */
public interface BooksRepository extends JpaRepository<BooksEntity, Long> {

    /** Served by unique constraint/index {@code uq_book_isbn}. */
    boolean existsByIsbn(String isbn);

    /**
     * Locks the book row ({@code FOR NO KEY UPDATE}: blocks other stock writers and lockers, but not the
     * {@code FOR KEY SHARE} lock that inserting a referencing loan takes) and returns its latest committed
     * {@code available_copies}. Empty when the book does not exist. Uses {@code pk_book}.
     *
     * <p>Returns a plain number, not the entity, so the value always comes from the locked row.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    @Query(value = """
            SELECT available_copies
            FROM book
            WHERE id = :id
            FOR NO KEY UPDATE
            """, nativeQuery = true)
    Optional<Integer> lockAvailableCopiesById(@Param("id") long id);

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
}
