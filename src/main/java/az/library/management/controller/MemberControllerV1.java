package az.library.management.controller;

import az.library.management.model.request.MemberCreateRequestV1;
import az.library.management.model.response.MemberResponseV1;
import az.library.management.model.response.PageResponse;
import az.library.management.model.response.ErrorResponse;
import az.library.management.service.MembersService;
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
 * Üzvlərlə bağlı HTTP sorğularını (/api/v1/members) qəbul edən controller. Sorğunu MembersService-ə ötürür və
 * cavabı JSON kimi qaytarır.
 */
@Tag(name = "Members", description = "Library members")
@RestController
@RequestMapping(path = "/api/v1/members", produces = MediaType.APPLICATION_JSON_VALUE)
public class MemberControllerV1 {

    private final MembersService memberService;

    public MemberControllerV1(MembersService memberService) {
        this.memberService = memberService;
    }

    @Operation(operationId = "createMember", summary = "Register a member",
            description = "Email is stored lower-case and must be unique (case-insensitive). "
                    + "Unknown or server-owned properties (id, createdAt) are rejected.")
    @ApiResponse(responseCode = "201", description = "Created",
            headers = @Header(name = "Location", description = "URL of the new member", schema = @Schema(type = "string")),
            content = @Content(schema = @Schema(implementation = MemberResponseV1.class),
                    examples = @ExampleObject(value = ApiExamples.MEMBER)))
    @ApiResponse(responseCode = "400", description = "Invalid fields, malformed JSON or unknown properties",
            content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ErrorResponse.class),
                    examples = {
                            @ExampleObject(name = "VALIDATION_FAILED", value = ApiExamples.MEMBER_VALIDATION_FAILED),
                            @ExampleObject(name = "MALFORMED_REQUEST", value = ApiExamples.MALFORMED_REQUEST)}))
    @ApiResponse(responseCode = "409", description = "Email already registered",
            content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ErrorResponse.class),
                    examples = @ExampleObject(name = "MEMBER_EMAIL_ALREADY_EXISTS",
                            value = ApiExamples.MEMBER_EMAIL_ALREADY_EXISTS)))
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<MemberResponseV1> create(@Valid @RequestBody MemberCreateRequestV1 request) {
        MemberResponseV1 created = memberService.create(request);
        URI location = ServletUriComponentsBuilder.fromCurrentRequestUri()
                .path("/{id}").buildAndExpand(created.id()).toUri();
        return ResponseEntity.created(location).body(created);
    }

    @Operation(operationId = "getMember", summary = "Get a member by id")
    @ApiResponse(responseCode = "200", description = "OK",
            content = @Content(schema = @Schema(implementation = MemberResponseV1.class),
                    examples = @ExampleObject(value = ApiExamples.MEMBER)))
    @ApiResponse(responseCode = "400", description = "id is not a positive integer",
            content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ErrorResponse.class),
                    examples = @ExampleObject(name = "INVALID_PARAMETER", value = ApiExamples.INVALID_PARAMETER)))
    @ApiResponse(responseCode = "404", description = "No such member",
            content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ErrorResponse.class),
                    examples = @ExampleObject(name = "MEMBER_NOT_FOUND", value = ApiExamples.MEMBER_NOT_FOUND)))
    @GetMapping("/{id}")
    public MemberResponseV1 get(@Parameter(description = "Member id", example = "1")
                              @PathVariable("id") @Positive(message = "{validation.positive}") long id) {
        return memberService.get(id);
    }

    @Operation(operationId = "listMembers", summary = "List members", description = "Paged, ordered by id ascending.")
    @ApiResponse(responseCode = "200", description = "OK (typed page; example added by OpenApiConfig)")
    @ApiResponse(responseCode = "400", description = "page or size out of range, or not an integer",
            content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ErrorResponse.class),
                    examples = @ExampleObject(name = "INVALID_PARAMETER", value = ApiExamples.INVALID_PARAMETER)))
    @GetMapping
    public PageResponse<MemberResponseV1> list(
            @Parameter(description = "Zero-based page index (0-100000)", example = "0")
            @RequestParam(name = "page", defaultValue = "0")
            @Min(value = 0, message = "{validation.min}") @Max(value = Paging.MAX_PAGE, message = "{validation.max}") int page,
            @Parameter(description = "Page size (1-100)", example = "20")
            @RequestParam(name = "size", defaultValue = "20")
            @Min(value = 1, message = "{validation.min}") @Max(value = Paging.MAX_SIZE, message = "{validation.max}") int size) {
        return memberService.list(Paging.byIdAscending(page, size));
    }
}
