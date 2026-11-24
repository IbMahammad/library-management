package az.library.management.model.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Objects;

/**
 * A library member. Mapped to table {@code member} ({@code db/changelog/changes/V2__create_member_table.yaml}).
 *
 * <p>The e-mail must be passed already lower-cased: the database enforces {@code email = lower(email)}
 * ({@code ck_member_email_lower_case}) and uniqueness ({@code uq_member_email}).
 *
 * <p>Equality is object identity (no equals/hashCode override).
 */
@Entity
@Table(name = "member")
public class MembersEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "full_name", nullable = false, length = 255)
    private String fullName;

    @Column(name = "email", nullable = false, length = 254)
    private String email;

    /** Written only on INSERT (true), then only by {@code MembersRepository.setActive}, so saving edited details can never
     *  undo a deactivation. */
    @Column(name = "active", nullable = false, updatable = false)
    private boolean active = true;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** For JPA only. */
    protected MembersEntity() {
    }

    public MembersEntity(String fullName, String email, Instant createdAt) {
        this.fullName = Objects.requireNonNull(fullName, "fullName");
        this.email = Objects.requireNonNull(email, "email");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
    }

    public Long getId() {
        return id;
    }

    public String getFullName() {
        return fullName;
    }

    public String getEmail() {
        return email;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public boolean isActive() {
        return active;
    }

    /** Replaces the editable details. The e-mail must already be lower-cased (see class Javadoc). */
    public void changeDetails(String fullName, String email) {
        this.fullName = Objects.requireNonNull(fullName, "fullName");
        this.email = Objects.requireNonNull(email, "email");
    }
}
