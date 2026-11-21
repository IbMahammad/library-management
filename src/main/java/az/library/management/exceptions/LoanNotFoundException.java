package az.library.management.exceptions;

/** No loan with the given id (404). */
public class LoanNotFoundException extends ApiException {

    public LoanNotFoundException(long loanId) {
        super(ErrorCode.LOAN_NOT_FOUND, loanId);
    }
}
