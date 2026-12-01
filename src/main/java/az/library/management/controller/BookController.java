package az.library.management.controller;

import az.library.management.model.request.BookCreateRequest;
import az.library.management.model.request.BookPatchRequest;
import az.library.management.model.request.BookUpdateRequest;
import az.library.management.model.request.StockAdjustmentRequest;
import az.library.management.model.response.BookResponse;
import az.library.management.model.response.PageResponse;
import az.library.management.model.response.StockAdjustmentResponse;
import az.library.management.security.CurrentUser;
import az.library.management.service.BookService;
import az.library.management.service.StockAdjustmentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.net.URI;

/** HTTP endpoints for books (/api/books): catalogue, search, edits, archive and stock adjustments. */
@Tag(name = "Books", description = "Catalogue, archive and stock")
@RestController
@RequiredArgsConstructor
@RequestMapping(path = "/api/books", produces = MediaType.APPLICATION_JSON_VALUE)
public class BookController {

    private final BookService bookService;
    private final StockAdjustmentService stockService;

    @Operation(summary = "Add a book")
    @ApiResponse(responseCode = "201", description = "Created")
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<BookResponse> create(@Valid @RequestBody BookCreateRequest request) {
        BookResponse created = bookService.create(request);
        URI location = ServletUriComponentsBuilder.fromCurrentRequestUri()
                .path("/{id}").buildAndExpand(created.id()).toUri();
        return ResponseEntity.created(location).body(created);
    }

    @Operation(summary = "Get a book")
    @GetMapping("/{id}")
    public BookResponse get(@PathVariable("id") @Positive long id, CurrentUser user) {
        return bookService.get(id, user);
    }

    @Operation(summary = "List or search books", description = "A MEMBER never sees archived books.")
    @GetMapping
    public PageResponse<BookResponse> list(
            @Parameter(description = "Text in title, author or ISBN (case-insensitive)")
            @RequestParam(name = "q", required = false) @Size(max = 100) String q,
            @Parameter(description = "Librarian only: true = only archived, false = only active, empty = all. "
                    + "Ignored for members (they always see active books only).")
            @RequestParam(name = "archived", required = false) Boolean archived,
            @ParameterObject Pageable pageable,
            CurrentUser user) {
        return bookService.search(q, archived, user, pageable);
    }

    @Operation(summary = "Edit a book", description = "Replaces title, authors and isbn; an omitted or null isbn removes it.")
    @PutMapping(path = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public BookResponse update(@PathVariable("id") @Positive long id, @Valid @RequestBody BookUpdateRequest request) {
        return bookService.update(id, request);
    }

    @Operation(summary = "Partly edit a book",
            description = "Changes only the fields sent; a missing or null field (also isbn) stays as it is.")
    @PatchMapping(path = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public BookResponse patch(@PathVariable("id") @Positive long id, @Valid @RequestBody BookPatchRequest request) {
        return bookService.patch(id, request);
    }

    @Operation(summary = "Archive a book")
    @PostMapping("/{id}/archive")
    public BookResponse archive(@PathVariable("id") @Positive long id) {
        return bookService.archive(id);
    }

    @Operation(summary = "Reactivate a book")
    @PostMapping("/{id}/reactivate")
    public BookResponse reactivate(@PathVariable("id") @Positive long id) {
        return bookService.reactivate(id);
    }

    @Operation(summary = "Delete a book", description = "Only a book without loans or stock adjustments.")
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable("id") @Positive long id) {
        bookService.delete(id);
    }

    @Operation(summary = "Add or withdraw copies")
    @PostMapping(path = "/{id}/stock-adjustments", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public StockAdjustmentResponse adjustStock(@PathVariable("id") @Positive long id,
                                               @Valid @RequestBody StockAdjustmentRequest request) {
        return stockService.adjust(id, request);
    }

    @Operation(summary = "Stock-adjustment history")
    @GetMapping("/{id}/stock-adjustments")
    public PageResponse<StockAdjustmentResponse> listStockAdjustments(@PathVariable("id") @Positive long id,
                                                                      @ParameterObject Pageable pageable) {
        return stockService.listForBook(id, pageable);
    }
}
