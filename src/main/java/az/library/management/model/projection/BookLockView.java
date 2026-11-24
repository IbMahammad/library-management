package az.library.management.model.projection;

/**
 * Row-locked snapshot of one book, returned by {@code BooksRepository.lockById}. A projection (not the entity), so the
 * values always come from the locked database row, never from an older copy in the persistence context.
 */
public interface BookLockView {

    int getAvailableCopies();

    int getTotalCopies();

    boolean isArchived();
}
