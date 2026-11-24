package az.library.management.security;

import az.library.management.model.enums.UserRole;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * Who is calling, read from the verified JWT. Services use it for ownership checks: a MEMBER may only act on their
 * own member id, a LIBRARIAN on any.
 */
public record CurrentUser(String username, UserRole role, Long memberId) {

    public static final String ROLE_CLAIM = "role";
    public static final String MEMBER_ID_CLAIM = "memberId";

    public static CurrentUser from(Jwt jwt) {
        Object memberId = jwt.getClaim(MEMBER_ID_CLAIM);
        return new CurrentUser(jwt.getSubject(), UserRole.valueOf(jwt.getClaimAsString(ROLE_CLAIM)),
                memberId instanceof Number number ? number.longValue() : null);
    }

    public boolean isLibrarian() {
        return role == UserRole.LIBRARIAN;
    }

    /** True when this user may act for {@code otherMemberId}: a librarian always, a member only for themselves. */
    public boolean mayActFor(long otherMemberId) {
        return isLibrarian() || (memberId != null && memberId == otherMemberId);
    }
}
