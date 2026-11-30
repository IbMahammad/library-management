package az.library.management.mapper;

import az.library.management.model.entity.StockAdjustmentEntity;
import az.library.management.model.response.StockAdjustmentResponse;
import org.springframework.stereotype.Component;

/** Turns a stock-adjustment entity into the JSON response. */
@Component
public class StockAdjustmentMapper {

    public StockAdjustmentResponse toResponse(StockAdjustmentEntity adjustment) {
        return new StockAdjustmentResponse(adjustment.getId(), adjustment.getBook().getId(), adjustment.getType(),
                adjustment.getCopies(), adjustment.getReason(), adjustment.getTotalCopiesAfter(),
                adjustment.getAvailableCopiesAfter(), adjustment.getCreatedAt());
    }
}
