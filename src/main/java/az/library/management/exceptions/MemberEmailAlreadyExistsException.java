package az.library.management.exceptions;

/** Another member already uses this (lower-cased) e-mail (409). */
public class MemberEmailAlreadyExistsException extends ApiException {

    public MemberEmailAlreadyExistsException(String email) {
        super(ErrorCode.MEMBER_EMAIL_ALREADY_EXISTS, email);
    }
}
