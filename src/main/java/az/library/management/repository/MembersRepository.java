package az.library.management.repository;

import az.library.management.model.entity.MembersEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/** Member persistence. The lock and modifying methods must run inside the caller's transaction. */
public interface MembersRepository extends JpaRepository<MembersEntity, Long> {

    /** Served by unique constraint/index {@code uq_member_email}. Pass the e-mail already lower-cased. */
    boolean existsByEmail(String email);

    boolean existsByEmailAndIdNot(String email, Long id);

    /**
     * Locks the member row ({@code FOR NO KEY UPDATE}) and returns its latest committed {@code active} flag; this lock
     * serialises all borrows and administrative changes of one member across all application instances. Empty when
     * the member does not exist. Uses {@code pk_member}.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    @Query(value = "SELECT active FROM member WHERE id = :id FOR NO KEY UPDATE", nativeQuery = true)
    Optional<Boolean> lockById(@Param("id") long id);

    /** Returns 0 when the member does not exist. */
    @Transactional(propagation = Propagation.MANDATORY)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE member SET active = :active WHERE id = :id", nativeQuery = true)
    int setActive(@Param("id") long id, @Param("active") boolean active);

    /** Returns 0 when the member does not exist. A member with loans is rejected by the FK RESTRICT constraint. */
    @Transactional(propagation = Propagation.MANDATORY)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "DELETE FROM member WHERE id = :id", nativeQuery = true)
    int deleteMember(@Param("id") long id);

    /** Pages members with optional filters ({@code null} = no filter); {@code text} is a lower-case LIKE pattern. */
    @Query("""
            select m from MembersEntity m
            where (:active is null or m.active = :active)
              and (:text is null or lower(m.fullName) like :text escape '\\' or m.email like :text escape '\\')
            """)
    Page<MembersEntity> search(@Param("text") String text, @Param("active") Boolean active, Pageable pageable);
}
