package az.library.management.controller;

import az.library.management.model.request.MemberCreateRequestV1;
import az.library.management.model.request.MemberUpdateRequestV1;
import az.library.management.model.request.TextRules;
import az.library.management.model.response.MemberResponseV1;
import az.library.management.model.response.PageResponse;
import az.library.management.service.MemberService;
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

/** HTTP endpoints for members (/api/v1/members): registration, search, edits and deactivation. */
@Tag(name = "Members", description = "Library members.")
@RestController
@RequiredArgsConstructor
@RequestMapping(path = "/api/v1/members", produces = MediaType.APPLICATION_JSON_VALUE)
public class MemberControllerV1 {

    private final MemberService memberService;

    @Operation(operationId = "createMember", summary = "Register a member",
            description = "Email is stored lower-case and must be unique (case-insensitive).")
    @ApiResponse(responseCode = "201", description = "Created",
            headers = @Header(name = "Location", description = "URL of the new member", schema = @Schema(type = "string")))
    @ApiResponse(responseCode = "409", description = "MEMBER_EMAIL_ALREADY_EXISTS")
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<MemberResponseV1> create(@Valid @RequestBody MemberCreateRequestV1 request) {
        MemberResponseV1 created = memberService.create(request);
        URI location = ServletUriComponentsBuilder.fromCurrentRequestUri()
                .path("/{id}").buildAndExpand(created.id()).toUri();
        return ResponseEntity.created(location).body(created);
    }

    @Operation(operationId = "getMyMember", summary = "The logged-in member's own record (MEMBER only)")
    @ApiResponse(responseCode = "200", description = "OK")
    @GetMapping("/me")
    public MemberResponseV1 me(@AuthenticationPrincipal Jwt jwt) {
        return memberService.me(CurrentUser.from(jwt));
    }

    @Operation(operationId = "getMember", summary = "Get a member by id")
    @ApiResponse(responseCode = "200", description = "OK")
    @ApiResponse(responseCode = "404", description = "MEMBER_NOT_FOUND")
    @GetMapping("/{id}")
    public MemberResponseV1 get(@PathVariable("id") @Positive(message = "{validation.positive}") long id) {
        return memberService.get(id);
    }

    @Operation(operationId = "listMembers", summary = "List or search members",
            description = "Paged, ordered by id ascending. Without filters every member is listed, inactive ones included.")
    @GetMapping
    public PageResponse<MemberResponseV1> list(
            @Parameter(description = "Text in the full name or e-mail (case-insensitive)")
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

    @Operation(operationId = "updateMember", summary = "Edit a member's name and e-mail",
            description = "Replaces both fields. The active flag cannot be changed here (sending it is 400).")
    @ApiResponse(responseCode = "200", description = "OK")
    @ApiResponse(responseCode = "404", description = "MEMBER_NOT_FOUND")
    @ApiResponse(responseCode = "409", description = "MEMBER_EMAIL_ALREADY_EXISTS")
    @PutMapping(path = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public MemberResponseV1 update(@PathVariable("id") @Positive(message = "{validation.positive}") long id,
                                   @Valid @RequestBody MemberUpdateRequestV1 request) {
        return memberService.update(id, request);
    }

    @Operation(operationId = "deactivateMember", summary = "Deactivate a member",
            description = "An inactive member cannot borrow (409 MEMBER_INACTIVE) but can return loans; the e-mail stays "
                    + "reserved. Deactivating an inactive member changes nothing.")
    @ApiResponse(responseCode = "200", description = "OK")
    @ApiResponse(responseCode = "404", description = "MEMBER_NOT_FOUND")
    @PostMapping("/{id}/deactivate")
    public MemberResponseV1 deactivate(@PathVariable("id") @Positive(message = "{validation.positive}") long id) {
        return memberService.deactivate(id);
    }

    @Operation(operationId = "reactivateMember", summary = "Reactivate a member")
    @ApiResponse(responseCode = "200", description = "OK")
    @ApiResponse(responseCode = "404", description = "MEMBER_NOT_FOUND")
    @PostMapping("/{id}/reactivate")
    public MemberResponseV1 reactivate(@PathVariable("id") @Positive(message = "{validation.positive}") long id) {
        return memberService.reactivate(id);
    }

    @Operation(operationId = "deleteMember", summary = "Delete a member registered by mistake",
            description = "Only a member without any loan can be deleted; otherwise deactivate them.")
    @ApiResponse(responseCode = "204", description = "Deleted")
    @ApiResponse(responseCode = "404", description = "MEMBER_NOT_FOUND")
    @ApiResponse(responseCode = "409", description = "MEMBER_HAS_HISTORY")
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable("id") @Positive(message = "{validation.positive}") long id) {
        memberService.delete(id);
    }
}
