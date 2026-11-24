package az.library.management.repository;

import az.library.management.model.entity.StockAdjustmentsEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

/** The stock-adjustment log. Index {@code ix_book_stock_adjustment_book_id_id} serves both queries. */
public interface StockAdjustmentsRepository extends JpaRepository<StockAdjustmentsEntity, Long> {

    Page<StockAdjustmentsEntity> findByBookId(long bookId, Pageable pageable);

    boolean existsByBookId(long bookId);
}
