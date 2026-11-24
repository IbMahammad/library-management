package az.library.management.model.entity;

import az.library.management.model.enums.UserRole;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * A login account (table {@code app_user}). The API only reads accounts; they are created by the seed data or by an
 * administrator directly in the database. A MEMBER account carries the id of the member it acts for.
 */
@Entity
@Table(name = "app_user")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AppUserEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    /** Stored lower-case. */
    @Column(name = "username", nullable = false, length = 50, updatable = false)
    private String username;

    /** BCrypt hash; the password itself is never stored. */
    @Column(name = "password_hash", nullable = false, length = 100, updatable = false)
    private String passwordHash;

    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, length = 16, updatable = false)
    private UserRole role;

    /** Null for a LIBRARIAN. */
    @Column(name = "member_id", updatable = false)
    private Long memberId;

    @Column(name = "enabled", nullable = false, updatable = false)
    private boolean enabled;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
