package az.library.management.repository;

import az.library.management.model.entity.StockAdjustmentEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

/** The append-only stock-adjustment log. */
public interface StockAdjustmentRepository extends JpaRepository<StockAdjustmentEntity, Long> {

    Page<StockAdjustmentEntity> findByBookId(long bookId, Pageable pageable);

    boolean existsByBookId(long bookId);
}
