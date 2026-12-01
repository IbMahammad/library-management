package az.library.management.controller;

import az.library.management.model.enums.LoanStatus;
import az.library.management.model.request.LoanCreateRequest;
import az.library.management.model.response.LoanResponse;
import az.library.management.model.response.PageResponse;
import az.library.management.security.CurrentUser;
import az.library.management.service.LoanService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.net.URI;

/** HTTP endpoints for borrowing and returning books (/api/loans). Business rules live in LoanService. */
@Tag(name = "Loans", description = "Borrow and return books")
@RestController
@RequiredArgsConstructor
@RequestMapping(path = "/api/loans", produces = MediaType.APPLICATION_JSON_VALUE)
public class LoanController {

    private final LoanService loanService;

    @Operation(summary = "Borrow a book", description = "A MEMBER may borrow only for their own memberId.")
    @ApiResponse(responseCode = "201", description = "Created")
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<LoanResponse> borrow(@Valid @RequestBody LoanCreateRequest request, CurrentUser user) {
        LoanResponse created = loanService.borrow(request, user);
        URI location = ServletUriComponentsBuilder.fromCurrentRequestUri()
                .path("/{id}").buildAndExpand(created.id()).toUri();
        return ResponseEntity.created(location).body(created);
    }

    @Operation(summary = "Return a book", description = "A MEMBER gets 404 LOAN_NOT_FOUND for another member's loan.")
    @PostMapping("/{id}/return")
    public LoanResponse returnLoan(@PathVariable("id") @Positive long id, CurrentUser user) {
        return loanService.returnLoan(id, user);
    }

    @Operation(summary = "Get a loan", description = "A MEMBER gets 404 LOAN_NOT_FOUND for another member's loan.")
    @GetMapping("/{id}")
    public LoanResponse get(@PathVariable("id") @Positive long id, CurrentUser user) {
        return loanService.get(id, user);
    }

    @Operation(summary = "List loans", description = "A MEMBER sees only their own loans.")
    @GetMapping
    public PageResponse<LoanResponse> list(
            @Parameter(description = "Librarian: any member. Member: only their own id (another id is 403).")
            @RequestParam(name = "memberId", required = false) @Positive Long memberId,
            @Parameter(description = "Only loans in this status")
            @RequestParam(name = "status", required = false) LoanStatus status,
            @Parameter(description = "true: only ACTIVE loans past their dueDate")
            @RequestParam(name = "overdue", defaultValue = "false") boolean overdue,
            @ParameterObject Pageable pageable,
            CurrentUser user) {
        return loanService.list(memberId, status, overdue, user, pageable);
    }
}
