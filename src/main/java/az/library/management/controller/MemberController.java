package az.library.management.controller;

import az.library.management.model.request.MemberCreateRequest;
import az.library.management.model.request.MemberPatchRequest;
import az.library.management.model.request.MemberUpdateRequest;
import az.library.management.model.response.MemberResponse;
import az.library.management.model.response.PageResponse;
import az.library.management.security.CurrentUser;
import az.library.management.service.MemberService;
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

/** HTTP endpoints for members (/api/members): registration, search, edits and deactivation. */
@Tag(name = "Members", description = "Library members")
@RestController
@RequiredArgsConstructor
@RequestMapping(path = "/api/members", produces = MediaType.APPLICATION_JSON_VALUE)
public class MemberController {

    private final MemberService memberService;

    @Operation(summary = "Register a member")
    @ApiResponse(responseCode = "201", description = "Created")
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<MemberResponse> create(@Valid @RequestBody MemberCreateRequest request) {
        MemberResponse created = memberService.create(request);
        URI location = ServletUriComponentsBuilder.fromCurrentRequestUri()
                .path("/{id}").buildAndExpand(created.id()).toUri();
        return ResponseEntity.created(location).body(created);
    }

    @Operation(summary = "My member record", description = "MEMBER role only.")
    @GetMapping("/me")
    public MemberResponse me(CurrentUser user) {
        return memberService.me(user);
    }

    @Operation(summary = "Get a member")
    @GetMapping("/{id}")
    public MemberResponse get(@PathVariable("id") @Positive long id) {
        return memberService.get(id);
    }

    @Operation(summary = "List or search members")
    @GetMapping
    public PageResponse<MemberResponse> list(
            @Parameter(description = "Text in full name or e-mail (case-insensitive)")
            @RequestParam(name = "q", required = false) @Size(max = 100) String q,
            @Parameter(description = "true: only active members; false: only inactive members")
            @RequestParam(name = "active", required = false) Boolean active,
            @ParameterObject Pageable pageable) {
        return memberService.search(q, active, pageable);
    }

    @Operation(summary = "Edit a member")
    @PutMapping(path = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public MemberResponse update(@PathVariable("id") @Positive long id,
                                 @Valid @RequestBody MemberUpdateRequest request) {
        return memberService.update(id, request);
    }

    @Operation(summary = "Partly edit a member",
            description = "Changes only the fields sent; a missing or null field stays as it is.")
    @PatchMapping(path = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public MemberResponse patch(@PathVariable("id") @Positive long id,
                                @Valid @RequestBody MemberPatchRequest request) {
        return memberService.patch(id, request);
    }

    @Operation(summary = "Deactivate a member")
    @PostMapping("/{id}/deactivate")
    public MemberResponse deactivate(@PathVariable("id") @Positive long id) {
        return memberService.deactivate(id);
    }

    @Operation(summary = "Reactivate a member")
    @PostMapping("/{id}/reactivate")
    public MemberResponse reactivate(@PathVariable("id") @Positive long id) {
        return memberService.reactivate(id);
    }

    @Operation(summary = "Delete a member", description = "Only a member without loans.")
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable("id") @Positive long id) {
        memberService.delete(id);
    }
}
