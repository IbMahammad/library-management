package az.library.management.repository;

import az.library.management.model.entity.AuthorEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Author persistence. */
public interface AuthorRepository extends JpaRepository<AuthorEntity, Long> {

    /** Case-insensitive "contains" search in the full name; lower() runs in PostgreSQL. */
    @Query("select a from AuthorEntity a where lower(a.fullName) like lower(concat('%', :query, '%'))")
    Page<AuthorEntity> search(@Param("query") String query, Pageable pageable);
}
