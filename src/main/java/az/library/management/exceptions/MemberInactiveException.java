package az.library.management.exceptions;

/** An inactive member cannot borrow (409). */
public class MemberInactiveException extends ApiException {

    public MemberInactiveException(long memberId) {
        super(ErrorCode.MEMBER_INACTIVE, memberId);
    }
}
