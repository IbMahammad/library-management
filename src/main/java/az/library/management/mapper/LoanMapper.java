package az.library.management.mapper;

import az.library.management.config.LibraryProperties;
import az.library.management.model.entity.LoanEntity;
import az.library.management.model.enums.LoanStatus;
import az.library.management.model.response.LoanResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;

/** Turns a loan entity into the JSON response, including the computed {@code overdue} flag. */
@Component
@RequiredArgsConstructor
public class LoanMapper {

    private final Clock clock;
    private final LibraryProperties properties;

    public LoanResponse toResponse(LoanEntity loan) {
        // Computed for today in the business zone, so it is never stale (it is not stored in the database).
        LocalDate today = LocalDate.ofInstant(clock.instant(), properties.businessZone());
        boolean overdue = loan.getStatus() == LoanStatus.ACTIVE && today.isAfter(loan.getDueDate());
        return new LoanResponse(loan.getId(), loan.getBook().getId(), loan.getMember().getId(), loan.getStatus(),
                loan.getBorrowDate(), loan.getDueDate(), loan.getReturnDate(), overdue);
    }
}
