package az.library.management.exceptions;

/** Only an ACTIVE loan can be returned (409). */
public class LoanAlreadyReturnedException extends ApiException {

    public LoanAlreadyReturnedException(long loanId) {
        super(ErrorCode.LOAN_ALREADY_RETURNED, loanId);
    }
}
