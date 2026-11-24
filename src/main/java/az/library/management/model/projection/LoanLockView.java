package az.library.management.model.projection;

import az.library.management.model.enums.LoanStatus;

/**
 * Row-locked snapshot of one loan, returned by {@code LoansRepository.lockById}. A projection (not the entity), so the
 * values always come from the locked database row, never from an older copy in the persistence context.
 */
public interface LoanLockView {

    Long getBookId();

    Long getMemberId();

    LoanStatus getStatus();
}
