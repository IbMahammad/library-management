package az.library.management.exceptions;

/** A member with loans cannot be deleted; deactivate them instead (409). */
public class MemberHasHistoryException extends ApiException {

    public MemberHasHistoryException(long memberId) {
        super(ErrorCode.MEMBER_HAS_HISTORY, memberId);
    }
}
