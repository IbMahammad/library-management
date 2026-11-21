package az.library.management.exceptions;

/** No member with the given id (404). */
public class MemberNotFoundException extends ApiException {

    public MemberNotFoundException(long memberId) {
        super(ErrorCode.MEMBER_NOT_FOUND, memberId);
    }
}
