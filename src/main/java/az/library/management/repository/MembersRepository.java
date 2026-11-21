package az.library.management.repository;

import az.library.management.model.entity.MembersEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

/** Member persistence. {@link #lockById} must run inside the caller's transaction. */
public interface MembersRepository extends JpaRepository<MembersEntity, Long> {

    /** Served by unique constraint/index {@code uq_member_email}. Pass the e-mail already lower-cased. */
    boolean existsByEmail(String email);

    /**
     * Locks the member row ({@code FOR NO KEY UPDATE}); this lock serialises all borrows of one member across all
     * application instances. Empty when the member does not exist. Uses {@code pk_member}.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    @Query(value = "SELECT id FROM member WHERE id = :id FOR NO KEY UPDATE", nativeQuery = true)
    Optional<Long> lockById(@Param("id") long id);
}
