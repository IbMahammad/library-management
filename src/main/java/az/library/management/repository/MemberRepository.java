package az.library.management.repository;

import az.library.management.model.entity.MemberEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/** Member persistence. Lock and modifying methods must run inside the caller's transaction ({@code MANDATORY}). */
public interface MemberRepository extends JpaRepository<MemberEntity, Long> {

    /**
     * Locks the member row and returns its latest committed {@code active} flag (empty when it does not exist). This
     * lock serialises all borrows of one member, on every application instance.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    @Query(value = "SELECT active FROM member WHERE id = :id FOR NO KEY UPDATE", nativeQuery = true)
    Optional<Boolean> lockById(@Param("id") long id);

    @Transactional(propagation = Propagation.MANDATORY)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE member SET active = :active WHERE id = :id", nativeQuery = true)
    int setActive(@Param("id") long id, @Param("active") boolean active);

    @Transactional(propagation = Propagation.MANDATORY)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "DELETE FROM member WHERE id = :id", nativeQuery = true)
    int deleteMember(@Param("id") long id);

    /** {@code text} is a lower-case LIKE pattern; null = no filter. */
    @Query("""
            select m from MemberEntity m
            where (:active is null or m.active = :active)
              and (:text is null or lower(m.fullName) like :text escape '\\' or m.email like :text escape '\\')
            """)
    Page<MemberEntity> search(@Param("text") String text, @Param("active") Boolean active, Pageable pageable);
}
