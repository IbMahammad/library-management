package az.library.management.controller;

import az.library.management.model.request.LoanCreateRequestV1;
import az.library.management.model.response.LoanResponseV1;
import az.library.management.model.response.PageResponse;
import az.library.management.model.enums.LoanStatus;
import az.library.management.model.response.ErrorResponse;
import az.library.management.service.LoansService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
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
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.net.URI;

import static az.library.management.controller.ApiExamples.PROBLEM_JSON;

/**
 * Kitabın götürülməsi və qaytarılması üçün HTTP sorğularını (/api/v1/loans) qəbul edən controller. Biznes
 * qaydalarını LoansService yerinə yetirir; controller sorğunu ötürür və cavabı qaytarır.
 */
@Tag(name = "Loans", description = "Borrowing and returning books")
@RestController
@RequestMapping(path = "/api/v1/loans", produces = MediaType.APPLICATION_JSON_VALUE)
public class LoanControllerV1 {

    private final LoansService loanService;

    public LoanControllerV1(LoansService loanService) {
        this.loanService = loanService;
    }

    @Operation(operationId = "borrowBook", summary = "Borrow a book",
            description = "Creates an ACTIVE loan with borrowDate = today (Asia/Baku) and takes one copy off the shelf. "
                    + "Rules are checked in this order: member exists (404 MEMBER_NOT_FOUND), book exists "
                    + "(404 BOOK_NOT_FOUND), a copy is available (409 BOOK_UNAVAILABLE), and the member has fewer "
                    + "than 3 ACTIVE loans (409 LOAN_LIMIT_REACHED). A 409 means nothing was changed. "
                    + "503 CONCURRENCY_TIMEOUT means the request was rolled back and can be retried after Retry-After "
                    + "seconds. For 503 DATABASE_UNAVAILABLE or 500 the outcome may be unknown, so re-read the "
                    + "member's loans before retrying.")
    @ApiResponse(responseCode = "201", description = "Loan created",
            headers = @Header(name = "Location", description = "URL of the new loan", schema = @Schema(type = "string")),
            content = @Content(schema = @Schema(implementation = LoanResponseV1.class),
                    examples = @ExampleObject(value = ApiExamples.LOAN_ACTIVE)))
    @ApiResponse(responseCode = "400", description = "Missing/non-positive ids, malformed JSON or unknown properties",
            content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ErrorResponse.class),
                    examples = {
                            @ExampleObject(name = "VALIDATION_FAILED", value = ApiExamples.LOAN_VALIDATION_FAILED),
                            @ExampleObject(name = "MALFORMED_REQUEST", value = ApiExamples.MALFORMED_REQUEST)}))
    @ApiResponse(responseCode = "404", description = "Member or book does not exist",
            content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ErrorResponse.class),
                    examples = {
                            @ExampleObject(name = "MEMBER_NOT_FOUND", value = ApiExamples.BORROW_MEMBER_NOT_FOUND),
                            @ExampleObject(name = "BOOK_NOT_FOUND", value = ApiExamples.BORROW_BOOK_NOT_FOUND)}))
    @ApiResponse(responseCode = "409", description = "No copy available, or the member already has 3 ACTIVE loans",
            content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ErrorResponse.class),
                    examples = {
                            @ExampleObject(name = "BOOK_UNAVAILABLE", value = ApiExamples.BOOK_UNAVAILABLE),
                            @ExampleObject(name = "LOAN_LIMIT_REACHED", value = ApiExamples.LOAN_LIMIT_REACHED)}))
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<LoanResponseV1> borrow(@Valid @RequestBody LoanCreateRequestV1 request) {
        LoanResponseV1 created = loanService.borrow(request);
        URI location = ServletUriComponentsBuilder.fromCurrentRequestUri()
                .path("/{id}").buildAndExpand(created.id()).toUri();
        return ResponseEntity.created(location).body(created);
    }

    @Operation(operationId = "returnLoan", summary = "Return a borrowed book",
            description = "Marks an ACTIVE loan RETURNED with returnDate = today (Asia/Baku) and puts the copy back. "
                    + "No request body. Returning an already returned loan is 409 LOAN_ALREADY_RETURNED, and the "
                    + "original returnDate is kept.")
    @ApiResponse(responseCode = "200", description = "Loan returned",
            content = @Content(schema = @Schema(implementation = LoanResponseV1.class),
                    examples = @ExampleObject(value = ApiExamples.LOAN_RETURNED)))
    @ApiResponse(responseCode = "400", description = "id is not a positive integer",
            content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ErrorResponse.class),
                    examples = @ExampleObject(name = "INVALID_PARAMETER", value = ApiExamples.INVALID_PARAMETER)))
    @ApiResponse(responseCode = "404", description = "No such loan",
            content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ErrorResponse.class),
                    examples = @ExampleObject(name = "LOAN_NOT_FOUND", value = ApiExamples.LOAN_NOT_FOUND)))
    @ApiResponse(responseCode = "409", description = "Loan already returned",
            content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ErrorResponse.class),
                    examples = @ExampleObject(name = "LOAN_ALREADY_RETURNED", value = ApiExamples.LOAN_ALREADY_RETURNED)))
    @PostMapping("/{id}/return")
    public LoanResponseV1 returnLoan(@Parameter(description = "Loan id", example = "10")
                                   @PathVariable("id") @Positive(message = "{validation.positive}") long id) {
        return loanService.returnLoan(id);
    }

    @Operation(operationId = "getLoan", summary = "Get a loan by id")
    @ApiResponse(responseCode = "200", description = "OK",
            content = @Content(schema = @Schema(implementation = LoanResponseV1.class),
                    examples = @ExampleObject(value = ApiExamples.LOAN_ACTIVE)))
    @ApiResponse(responseCode = "400", description = "id is not a positive integer",
            content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ErrorResponse.class),
                    examples = @ExampleObject(name = "INVALID_PARAMETER", value = ApiExamples.INVALID_PARAMETER)))
    @ApiResponse(responseCode = "404", description = "No such loan",
            content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ErrorResponse.class),
                    examples = @ExampleObject(name = "LOAN_NOT_FOUND", value = ApiExamples.LOAN_NOT_FOUND)))
    @GetMapping("/{id}")
    public LoanResponseV1 get(@Parameter(description = "Loan id", example = "10")
                            @PathVariable("id") @Positive(message = "{validation.positive}") long id) {
        return loanService.get(id);
    }

    @Operation(operationId = "listLoans", summary = "List loans",
            description = "Paged, ordered by id ascending. Optional filters: memberId, and status (ACTIVE or RETURNED, "
                    + "case-sensitive).")
    @ApiResponse(responseCode = "200", description = "OK (typed page; example added by OpenApiConfig)")
    @ApiResponse(responseCode = "400", description = "Invalid memberId, status, page or size",
            content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ErrorResponse.class),
                    examples = @ExampleObject(name = "INVALID_PARAMETER", value = ApiExamples.INVALID_PAGE_PARAMETER)))
    @GetMapping
    public PageResponse<LoanResponseV1> list(
            @Parameter(description = "Only loans of this member", example = "1")
            @RequestParam(name = "memberId", required = false) @Positive(message = "{validation.positive}") Long memberId,
            @Parameter(description = "Only loans in this status", example = "ACTIVE")
            @RequestParam(name = "status", required = false) LoanStatus status,
            @Parameter(description = "Zero-based page index (0-100000)", example = "0")
            @RequestParam(name = "page", defaultValue = "0")
            @Min(value = 0, message = "{validation.min}") @Max(value = Paging.MAX_PAGE, message = "{validation.max}") int page,
            @Parameter(description = "Page size (1-100)", example = "20")
            @RequestParam(name = "size", defaultValue = "20")
            @Min(value = 1, message = "{validation.min}") @Max(value = Paging.MAX_SIZE, message = "{validation.max}") int size) {
        return loanService.list(memberId, status, Paging.byIdAscending(page, size));
    }
}
