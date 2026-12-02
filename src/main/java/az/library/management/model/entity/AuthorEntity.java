package az.library.management.model.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.Objects;

/**
 * An author (table {@code author}). The name is kept exactly as entered (only stripped): the unique index
 * {@code uq_author_full_name} on {@code lower(full_name)} makes it unique case-insensitively, so Java never lower-cases
 * it (Java and PostgreSQL lower-case letters such as the Azerbaijani "İ" differently).
 */
@Entity
@Table(name = "author")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AuthorEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "full_name", nullable = false, length = 255)
        private String fullName;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public AuthorEntity(String fullName, Instant createdAt) {
        this.fullName = Objects.requireNonNull(fullName, "fullName");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
    }

    /** Renames the author; every book of this author shows the new name, because books only store the link. */
    public void changeDetails(String fullName) {
        this.fullName = Objects.requireNonNull(fullName, "fullName");
    }
}
