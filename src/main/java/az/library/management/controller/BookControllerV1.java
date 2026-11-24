package az.library.management.controller;

import az.library.management.model.request.BookCreateRequestV1;
import az.library.management.model.request.BookUpdateRequestV1;
import az.library.management.model.request.StockAdjustmentRequestV1;
import az.library.management.model.request.TextRules;
import az.library.management.model.response.BookResponseV1;
import az.library.management.model.response.PageResponse;
import az.library.management.model.response.StockAdjustmentResponseV1;
import az.library.management.service.BookService;
import az.library.management.service.StockAdjustmentService;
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
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import lombok.RequiredArgsConstructor;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.net.URI;

/** HTTP endpoints for books (/api/v1/books): catalogue, search, edits, archive and stock adjustments. */
@Tag(name = "Books", description = "Catalogue, archive and stock")
@RestController
@RequiredArgsConstructor
@RequestMapping(path = "/api/v1/books", produces = MediaType.APPLICATION_JSON_VALUE)
public class BookControllerV1 {

    private final BookService bookService;
    private final StockAdjustmentService stockService;

    @Operation(summary = "Add a book")
    @ApiResponse(responseCode = "201", description = "Created")
    @ApiResponse(responseCode = "409", description = "BOOK_ISBN_ALREADY_EXISTS")
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<BookResponseV1> create(@Valid @RequestBody BookCreateRequestV1 request) {
        BookResponseV1 created = bookService.create(request);
        URI location = ServletUriComponentsBuilder.fromCurrentRequestUri()
                .path("/{id}").buildAndExpand(created.id()).toUri();
        return ResponseEntity.created(location).body(created);
    }

    @Operation(summary = "Get a book")
    @ApiResponse(responseCode = "404", description = "BOOK_NOT_FOUND")
    @GetMapping("/{id}")
    public BookResponseV1 get(@PathVariable("id") @Positive(message = "{validation.positive}") long id,
                              @AuthenticationPrincipal Jwt jwt) {
        return bookService.get(id, CurrentUser.from(jwt));
    }

    @Operation(summary = "List or search books", description = "A MEMBER never sees archived books.")
    @GetMapping
    public PageResponse<BookResponseV1> list(
            @Parameter(description = "Text in title, author or ISBN (case-insensitive)")
            @RequestParam(name = "q", required = false)
            @Size(max = 100, message = "{validation.size.max}")
            @Pattern(regexp = TextRules.SAFE_TEXT, message = "{validation.text.invalid}") String q,
            @Parameter(description = "true: only archived books; false: only books not archived")
            @RequestParam(name = "archived", required = false) Boolean archived,
            @RequestParam(name = "page", defaultValue = "0")
            @Min(value = 0, message = "{validation.min}") @Max(value = Paging.MAX_PAGE, message = "{validation.max}") int page,
            @RequestParam(name = "size", defaultValue = "20")
            @Min(value = 1, message = "{validation.min}") @Max(value = Paging.MAX_SIZE, message = "{validation.max}") int size,
            @AuthenticationPrincipal Jwt jwt) {
        return bookService.search(q, archived, CurrentUser.from(jwt), Paging.byIdAscending(page, size));
    }

    @Operation(summary = "Edit a book", description = "An omitted or null isbn removes it.")
    @ApiResponse(responseCode = "404", description = "BOOK_NOT_FOUND")
    @ApiResponse(responseCode = "409", description = "BOOK_ISBN_ALREADY_EXISTS")
    @PutMapping(path = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public BookResponseV1 update(@PathVariable("id") @Positive(message = "{validation.positive}") long id,
                                 @Valid @RequestBody BookUpdateRequestV1 request) {
        return bookService.update(id, request);
    }

    @Operation(summary = "Archive a book")
    @ApiResponse(responseCode = "404", description = "BOOK_NOT_FOUND")
    @PostMapping("/{id}/archive")
    public BookResponseV1 archive(@PathVariable("id") @Positive(message = "{validation.positive}") long id) {
        return bookService.archive(id);
    }

    @Operation(summary = "Reactivate a book")
    @ApiResponse(responseCode = "404", description = "BOOK_NOT_FOUND")
    @PostMapping("/{id}/reactivate")
    public BookResponseV1 reactivate(@PathVariable("id") @Positive(message = "{validation.positive}") long id) {
        return bookService.reactivate(id);
    }

    @Operation(summary = "Delete a book", description = "Only a book without loans or stock adjustments.")
    @ApiResponse(responseCode = "404", description = "BOOK_NOT_FOUND")
    @ApiResponse(responseCode = "409", description = "BOOK_HAS_HISTORY")
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable("id") @Positive(message = "{validation.positive}") long id) {
        bookService.delete(id);
    }

    @Operation(summary = "Add or withdraw copies")
    @ApiResponse(responseCode = "404", description = "BOOK_NOT_FOUND")
    @ApiResponse(responseCode = "409", description = "NOT_ENOUGH_AVAILABLE_COPIES, TOTAL_COPIES_LIMIT_EXCEEDED")
    @PostMapping(path = "/{id}/stock-adjustments", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public StockAdjustmentResponseV1 adjustStock(@PathVariable("id") @Positive(message = "{validation.positive}") long id,
                                                 @Valid @RequestBody StockAdjustmentRequestV1 request) {
        return stockService.adjust(id, request);
    }

    @Operation(summary = "Stock-adjustment history")
    @ApiResponse(responseCode = "404", description = "BOOK_NOT_FOUND")
    @GetMapping("/{id}/stock-adjustments")
    public PageResponse<StockAdjustmentResponseV1> listStockAdjustments(
            @PathVariable("id") @Positive(message = "{validation.positive}") long id,
            @RequestParam(name = "page", defaultValue = "0")
            @Min(value = 0, message = "{validation.min}") @Max(value = Paging.MAX_PAGE, message = "{validation.max}") int page,
            @RequestParam(name = "size", defaultValue = "20")
            @Min(value = 1, message = "{validation.min}") @Max(value = Paging.MAX_SIZE, message = "{validation.max}") int size) {
        return stockService.listForBook(id, Paging.byIdAscending(page, size));
    }
}
