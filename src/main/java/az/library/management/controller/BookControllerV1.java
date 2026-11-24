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
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Schema;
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
@Tag(name = "Books", description = "Catalogue, search, archive and stock of books.")
@RestController
@RequiredArgsConstructor
@RequestMapping(path = "/api/v1/books", produces = MediaType.APPLICATION_JSON_VALUE)
public class BookControllerV1 {

    private final BookService bookService;
    private final StockAdjustmentService stockService;

    @Operation(operationId = "createBook", summary = "Add a book",
            description = "availableCopies is server-owned and starts equal to totalCopies.")
    @ApiResponse(responseCode = "201", description = "Created",
            headers = @Header(name = "Location", description = "URL of the new book", schema = @Schema(type = "string")))
    @ApiResponse(responseCode = "409", description = "BOOK_ISBN_ALREADY_EXISTS")
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<BookResponseV1> create(@Valid @RequestBody BookCreateRequestV1 request) {
        BookResponseV1 created = bookService.create(request);
        URI location = ServletUriComponentsBuilder.fromCurrentRequestUri()
                .path("/{id}").buildAndExpand(created.id()).toUri();
        return ResponseEntity.created(location).body(created);
    }

    @Operation(operationId = "getBook", summary = "Get a book by id")
    @ApiResponse(responseCode = "200", description = "OK")
    @ApiResponse(responseCode = "404", description = "BOOK_NOT_FOUND")
    @GetMapping("/{id}")
    public BookResponseV1 get(@PathVariable("id") @Positive(message = "{validation.positive}") long id,
                              @AuthenticationPrincipal Jwt jwt) {
        return bookService.get(id, CurrentUser.from(jwt));
    }

    @Operation(operationId = "listBooks", summary = "List or search books",
            description = "Paged, ordered by id ascending. Without filters a LIBRARIAN gets every book, archived ones "
                    + "included; a MEMBER only ever sees books that are not archived.")
    @GetMapping
    public PageResponse<BookResponseV1> list(
            @Parameter(description = "Text in the title, author or ISBN (case-insensitive; hyphens ignored in the ISBN)")
            @RequestParam(name = "q", required = false)
            @Size(max = 100, message = "{validation.size.max}")
            @Pattern(regexp = TextRules.SAFE_TEXT, message = "{validation.text.invalid}") String q,
            @Parameter(description = "true: only archived books; false: only books that are not archived")
            @RequestParam(name = "archived", required = false) Boolean archived,
            @RequestParam(name = "page", defaultValue = "0")
            @Min(value = 0, message = "{validation.min}") @Max(value = Paging.MAX_PAGE, message = "{validation.max}") int page,
            @RequestParam(name = "size", defaultValue = "20")
            @Min(value = 1, message = "{validation.min}") @Max(value = Paging.MAX_SIZE, message = "{validation.max}") int size,
            @AuthenticationPrincipal Jwt jwt) {
        return bookService.search(q, archived, CurrentUser.from(jwt), Paging.byIdAscending(page, size));
    }

    @Operation(operationId = "updateBook", summary = "Edit a book's title, author and ISBN",
            description = "Replaces all three fields; an omitted or null isbn removes it. Stock and the archived flag "
                    + "cannot be changed here (sending them is 400).")
    @ApiResponse(responseCode = "200", description = "OK")
    @ApiResponse(responseCode = "404", description = "BOOK_NOT_FOUND")
    @ApiResponse(responseCode = "409", description = "BOOK_ISBN_ALREADY_EXISTS")
    @PutMapping(path = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public BookResponseV1 update(@PathVariable("id") @Positive(message = "{validation.positive}") long id,
                                 @Valid @RequestBody BookUpdateRequestV1 request) {
        return bookService.update(id, request);
    }

    @Operation(operationId = "archiveBook", summary = "Archive a book",
            description = "An archived book cannot be borrowed (409 BOOK_ARCHIVED); its loans can still be returned. "
                    + "Archiving an archived book changes nothing.")
    @ApiResponse(responseCode = "200", description = "OK")
    @ApiResponse(responseCode = "404", description = "BOOK_NOT_FOUND")
    @PostMapping("/{id}/archive")
    public BookResponseV1 archive(@PathVariable("id") @Positive(message = "{validation.positive}") long id) {
        return bookService.archive(id);
    }

    @Operation(operationId = "reactivateBook", summary = "Take a book out of the archive")
    @ApiResponse(responseCode = "200", description = "OK")
    @ApiResponse(responseCode = "404", description = "BOOK_NOT_FOUND")
    @PostMapping("/{id}/reactivate")
    public BookResponseV1 reactivate(@PathVariable("id") @Positive(message = "{validation.positive}") long id) {
        return bookService.reactivate(id);
    }

    @Operation(operationId = "deleteBook", summary = "Delete a book created by mistake",
            description = "Only a book without any loan or stock adjustment can be deleted; otherwise archive it.")
    @ApiResponse(responseCode = "204", description = "Deleted")
    @ApiResponse(responseCode = "404", description = "BOOK_NOT_FOUND")
    @ApiResponse(responseCode = "409", description = "BOOK_HAS_HISTORY")
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable("id") @Positive(message = "{validation.positive}") long id) {
        bookService.delete(id);
    }

    @Operation(operationId = "adjustBookStock", summary = "Add copies or withdraw copies from the shelf",
            description = "ADD raises totalCopies and availableCopies (total at most 10000). WITHDRAW lowers both and "
                    + "only takes copies that are on the shelf; a book may end up with 0 copies. The reason is kept in "
                    + "the book's adjustment history. There is no Location header: read the history instead.")
    @ApiResponse(responseCode = "201", description = "Stock changed and the adjustment recorded")
    @ApiResponse(responseCode = "404", description = "BOOK_NOT_FOUND")
    @ApiResponse(responseCode = "409", description = "NOT_ENOUGH_AVAILABLE_COPIES or TOTAL_COPIES_LIMIT_EXCEEDED")
    @PostMapping(path = "/{id}/stock-adjustments", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public StockAdjustmentResponseV1 adjustStock(@PathVariable("id") @Positive(message = "{validation.positive}") long id,
                                                 @Valid @RequestBody StockAdjustmentRequestV1 request) {
        return stockService.adjust(id, request);
    }

    @Operation(operationId = "listBookStockAdjustments", summary = "A book's stock-adjustment history",
            description = "Paged, ordered by id ascending (oldest first). The copies a book was created with are not "
                    + "an adjustment.")
    @ApiResponse(responseCode = "200", description = "OK")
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
