package az.library.management.exceptions;

/** The member already holds the maximum number of ACTIVE loans (409, "Maksimum götürmə limitinə çatmısınız"). */
public class LoanLimitReachedException extends ApiException {

    public LoanLimitReachedException(int maxActiveLoans) {
        super(ErrorCode.LOAN_LIMIT_REACHED, maxActiveLoans);
    }
}
