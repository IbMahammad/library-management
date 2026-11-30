package az.library.management.controller;

import az.library.management.model.request.MemberCreateRequest;
import az.library.management.model.request.MemberUpdateRequest;
import az.library.management.model.request.TextRules;
import az.library.management.model.response.MemberResponse;
import az.library.management.model.response.PageResponse;
import az.library.management.service.MemberService;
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

/** HTTP endpoints for members (/api/members): registration, search, edits and deactivation. */
@Tag(name = "Members", description = "Library members")
@RestController
@RequiredArgsConstructor
@RequestMapping(path = "/api/members", produces = MediaType.APPLICATION_JSON_VALUE)
public class MemberController {

    private final MemberService memberService;

    @Operation(summary = "Register a member")
    @ApiResponse(responseCode = "201", description = "Created")
    @ApiResponse(responseCode = "409", description = "MEMBER_EMAIL_ALREADY_EXISTS")
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<MemberResponse> create(@Valid @RequestBody MemberCreateRequest request) {
        MemberResponse created = memberService.create(request);
        URI location = ServletUriComponentsBuilder.fromCurrentRequestUri()
                .path("/{id}").buildAndExpand(created.id()).toUri();
        return ResponseEntity.created(location).body(created);
    }

    @Operation(summary = "My member record", description = "MEMBER role only.")
    @GetMapping("/me")
    public MemberResponse me(@AuthenticationPrincipal Jwt jwt) {
        return memberService.me(CurrentUser.from(jwt));
    }

    @Operation(summary = "Get a member")
    @ApiResponse(responseCode = "404", description = "MEMBER_NOT_FOUND")
    @GetMapping("/{id}")
    public MemberResponse get(@PathVariable("id") @Positive(message = "{validation.positive}") long id) {
        return memberService.get(id);
    }

    @Operation(summary = "List or search members")
    @GetMapping
    public PageResponse<MemberResponse> list(
            @Parameter(description = "Text in full name or e-mail (case-insensitive)")
            @RequestParam(name = "q", required = false)
            @Size(max = 100, message = "{validation.size.max}")
            @Pattern(regexp = TextRules.SAFE_TEXT, message = "{validation.text.invalid}") String q,
            @Parameter(description = "true: only active members; false: only inactive members")
            @RequestParam(name = "active", required = false) Boolean active,
            @RequestParam(name = "page", defaultValue = "0")
            @Min(value = 0, message = "{validation.min}") @Max(value = Paging.MAX_PAGE, message = "{validation.max}") int page,
            @RequestParam(name = "size", defaultValue = "20")
            @Min(value = 1, message = "{validation.min}") @Max(value = Paging.MAX_SIZE, message = "{validation.max}") int size) {
        return memberService.search(q, active, Paging.byIdAscending(page, size));
    }

    @Operation(summary = "Edit a member")
    @ApiResponse(responseCode = "404", description = "MEMBER_NOT_FOUND")
    @ApiResponse(responseCode = "409", description = "MEMBER_EMAIL_ALREADY_EXISTS")
    @PutMapping(path = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public MemberResponse update(@PathVariable("id") @Positive(message = "{validation.positive}") long id,
                                 @Valid @RequestBody MemberUpdateRequest request) {
        return memberService.update(id, request);
    }

    @Operation(summary = "Deactivate a member")
    @ApiResponse(responseCode = "404", description = "MEMBER_NOT_FOUND")
    @PostMapping("/{id}/deactivate")
    public MemberResponse deactivate(@PathVariable("id") @Positive(message = "{validation.positive}") long id) {
        return memberService.deactivate(id);
    }

    @Operation(summary = "Reactivate a member")
    @ApiResponse(responseCode = "404", description = "MEMBER_NOT_FOUND")
    @PostMapping("/{id}/reactivate")
    public MemberResponse reactivate(@PathVariable("id") @Positive(message = "{validation.positive}") long id) {
        return memberService.reactivate(id);
    }

    @Operation(summary = "Delete a member", description = "Only a member without loans.")
    @ApiResponse(responseCode = "404", description = "MEMBER_NOT_FOUND")
    @ApiResponse(responseCode = "409", description = "MEMBER_HAS_HISTORY")
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable("id") @Positive(message = "{validation.positive}") long id) {
        memberService.delete(id);
    }
}
