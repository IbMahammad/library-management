package az.library.management.controller;

import az.library.management.model.enums.LoanStatus;
import az.library.management.model.request.LoanCreateRequestV1;
import az.library.management.model.response.LoanResponseV1;
import az.library.management.model.response.PageResponse;
import az.library.management.service.LoanService;
import az.library.management.security.CurrentUser;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import lombok.RequiredArgsConstructor;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.net.URI;

/** HTTP endpoints for borrowing and returning books (/api/v1/loans). Business rules live in LoanService. */
@Tag(name = "Loans", description = "Borrow and return books")
@RestController
@RequiredArgsConstructor
@RequestMapping(path = "/api/v1/loans", produces = MediaType.APPLICATION_JSON_VALUE)
public class LoanControllerV1 {

    private final LoanService loanService;

    @Operation(summary = "Borrow a book", description = "A MEMBER may borrow only for their own memberId.")
    @ApiResponse(responseCode = "201", description = "Created")
    @ApiResponse(responseCode = "404", description = "MEMBER_NOT_FOUND, BOOK_NOT_FOUND")
    @ApiResponse(responseCode = "409", description = "MEMBER_INACTIVE, BOOK_ARCHIVED, BOOK_UNAVAILABLE, LOAN_LIMIT_REACHED")
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<LoanResponseV1> borrow(@Valid @RequestBody LoanCreateRequestV1 request,
                                                 @AuthenticationPrincipal Jwt jwt) {
        LoanResponseV1 created = loanService.borrow(request, CurrentUser.from(jwt));
        URI location = ServletUriComponentsBuilder.fromCurrentRequestUri()
                .path("/{id}").buildAndExpand(created.id()).toUri();
        return ResponseEntity.created(location).body(created);
    }

    @Operation(summary = "Return a book")
    @ApiResponse(responseCode = "404", description = "LOAN_NOT_FOUND")
    @ApiResponse(responseCode = "409", description = "LOAN_ALREADY_RETURNED")
    @PostMapping("/{id}/return")
    public LoanResponseV1 returnLoan(@PathVariable("id") @Positive(message = "{validation.positive}") long id,
                                     @AuthenticationPrincipal Jwt jwt) {
        return loanService.returnLoan(id, CurrentUser.from(jwt));
    }

    @Operation(summary = "Get a loan")
    @ApiResponse(responseCode = "404", description = "LOAN_NOT_FOUND")
    @GetMapping("/{id}")
    public LoanResponseV1 get(@PathVariable("id") @Positive(message = "{validation.positive}") long id,
                              @AuthenticationPrincipal Jwt jwt) {
        return loanService.get(id, CurrentUser.from(jwt));
    }

    @Operation(summary = "List loans", description = "A MEMBER sees only their own loans.")
    @GetMapping
    public PageResponse<LoanResponseV1> list(
            @Parameter(description = "Only loans of this member")
            @RequestParam(name = "memberId", required = false) @Positive(message = "{validation.positive}") Long memberId,
            @Parameter(description = "Only loans in this status")
            @RequestParam(name = "status", required = false) LoanStatus status,
            @Parameter(description = "true: only ACTIVE loans past their dueDate")
            @RequestParam(name = "overdue", defaultValue = "false") boolean overdue,
            @RequestParam(name = "page", defaultValue = "0")
            @Min(value = 0, message = "{validation.min}") @Max(value = Paging.MAX_PAGE, message = "{validation.max}") int page,
            @RequestParam(name = "size", defaultValue = "20")
            @Min(value = 1, message = "{validation.min}") @Max(value = Paging.MAX_SIZE, message = "{validation.max}") int size,
            @AuthenticationPrincipal Jwt jwt) {
        return loanService.list(memberId, status, overdue, CurrentUser.from(jwt), Paging.byIdAscending(page, size));
    }
}
