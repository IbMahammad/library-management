package az.library.management.controller;

import az.library.management.model.request.AuthorCreateRequest;
import az.library.management.model.request.AuthorUpdateRequest;
import az.library.management.model.request.TextRules;
import az.library.management.model.response.AuthorResponse;
import az.library.management.model.response.PageResponse;
import az.library.management.service.AuthorService;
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

/** HTTP endpoints for authors (/api/authors): create, search, rename and delete. Books refer to authors by id. */
@Tag(name = "Authors", description = "Authors of the books")
@RestController
@RequiredArgsConstructor
@RequestMapping(path = "/api/authors", produces = MediaType.APPLICATION_JSON_VALUE)
public class AuthorController {

    private final AuthorService authorService;

    @Operation(summary = "Add an author")
    @ApiResponse(responseCode = "201", description = "Created")
    @ApiResponse(responseCode = "409", description = "AUTHOR_ALREADY_EXISTS")
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<AuthorResponse> create(@Valid @RequestBody AuthorCreateRequest request) {
        AuthorResponse created = authorService.create(request);
        URI location = ServletUriComponentsBuilder.fromCurrentRequestUri()
                .path("/{id}").buildAndExpand(created.id()).toUri();
        return ResponseEntity.created(location).body(created);
    }

    @Operation(summary = "Get an author")
    @ApiResponse(responseCode = "404", description = "AUTHOR_NOT_FOUND")
    @GetMapping("/{id}")
    public AuthorResponse get(@PathVariable("id") @Positive(message = "{validation.positive}") long id) {
        return authorService.get(id);
    }

    @Operation(summary = "List or search authors")
    @GetMapping
    public PageResponse<AuthorResponse> list(
            @Parameter(description = "Text in the full name (case-insensitive)")
            @RequestParam(name = "q", required = false)
            @Size(max = 100, message = "{validation.size.max}")
            @Pattern(regexp = TextRules.SAFE_TEXT, message = "{validation.text.invalid}") String q,
            @RequestParam(name = "page", defaultValue = "0")
            @Min(value = 0, message = "{validation.min}") @Max(value = Paging.MAX_PAGE, message = "{validation.max}") int page,
            @RequestParam(name = "size", defaultValue = "20")
            @Min(value = 1, message = "{validation.min}") @Max(value = Paging.MAX_SIZE, message = "{validation.max}") int size) {
        return authorService.search(q, Paging.byIdAscending(page, size));
    }

    @Operation(summary = "Rename an author", description = "Every book of the author shows the new name.")
    @ApiResponse(responseCode = "404", description = "AUTHOR_NOT_FOUND")
    @ApiResponse(responseCode = "409", description = "AUTHOR_ALREADY_EXISTS")
    @PutMapping(path = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public AuthorResponse update(@PathVariable("id") @Positive(message = "{validation.positive}") long id,
                                 @Valid @RequestBody AuthorUpdateRequest request) {
        return authorService.update(id, request);
    }

    @Operation(summary = "Delete an author", description = "Only an author without books.")
    @ApiResponse(responseCode = "404", description = "AUTHOR_NOT_FOUND")
    @ApiResponse(responseCode = "409", description = "AUTHOR_HAS_BOOKS")
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable("id") @Positive(message = "{validation.positive}") long id) {
        authorService.delete(id);
    }
}
