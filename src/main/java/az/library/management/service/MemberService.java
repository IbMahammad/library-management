package az.library.management.service;

import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.model.entity.MemberEntity;
import az.library.management.model.request.MemberCreateRequest;
import az.library.management.model.request.MemberUpdateRequest;
import az.library.management.model.response.MemberResponse;
import az.library.management.model.response.PageResponse;
import az.library.management.repository.LoanRepository;
import az.library.management.repository.MemberRepository;
import az.library.management.security.CurrentUser;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.Locale;

/**
 * Member administration: register, search, edit, deactivate and delete members. E-mails are stored lower-case, so the
 * unique constraint {@code uq_member_email} is case-insensitive; GlobalExceptionHandler maps a violation to
 * 409 MEMBER_EMAIL_ALREADY_EXISTS.
 */
@Service
@RequiredArgsConstructor
public class MemberService {

    private final MemberRepository memberRepository;
    private final LoanRepository loanRepository;
    private final Clock clock;

    @Transactional
    public MemberResponse create(MemberCreateRequest request) {
        MemberEntity member = new MemberEntity(request.fullName().strip(), request.email().toLowerCase(Locale.ROOT),
                clock.instant());
        return toResponse(memberRepository.saveAndFlush(member));
    }

    @Transactional(readOnly = true)
    public MemberResponse get(long id) {
        return memberRepository.findById(id)
                .map(MemberService::toResponse)
                .orElseThrow(() -> new ApiException(ErrorCode.MEMBER_NOT_FOUND));
    }

    /** The member record of the logged-in MEMBER. */
    @Transactional(readOnly = true)
    public MemberResponse me(CurrentUser user) {
        if (user.memberId() == null) {
            throw new ApiException(ErrorCode.MEMBER_NOT_FOUND);
        }
        return get(user.memberId());
    }

    /** {@code query} matches the full name or e-mail; null filters are not applied. */
    @Transactional(readOnly = true)
    public PageResponse<MemberResponse> search(String query, Boolean active, Pageable pageable) {
        String text = LikePatterns.contains(query);
        Page<MemberEntity> page = text == null
                ? memberRepository.findAllFiltered(active, pageable)
                : memberRepository.searchByText(text, active, pageable);
        return PageResponse.from(page, MemberService::toResponse);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public MemberResponse update(long id, MemberUpdateRequest request) {
        memberRepository.lockById(id).orElseThrow(() -> new ApiException(ErrorCode.MEMBER_NOT_FOUND));
        // Loaded after the lock, so this is the latest version. Dirty checking writes only name and e-mail.
        MemberEntity member = memberRepository.findById(id).orElseThrow();
        member.changeDetails(request.fullName().strip(), request.email().toLowerCase(Locale.ROOT));
        return toResponse(memberRepository.saveAndFlush(member));
    }

    @Transactional
    public MemberResponse deactivate(long id) {
        return setActive(id, false);
    }

    @Transactional
    public MemberResponse reactivate(long id) {
        return setActive(id, true);
    }

    /** Only a member without loans can be deleted; otherwise they must be deactivated. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(long id) {
        // While we hold the lock no borrow by this member can start, so the check stays true.
        memberRepository.lockById(id).orElseThrow(() -> new ApiException(ErrorCode.MEMBER_NOT_FOUND));
        if (loanRepository.existsByMemberId(id)) {
            throw new ApiException(ErrorCode.MEMBER_HAS_HISTORY);
        }
        RowCounts.requireExactlyOne(memberRepository.deleteMember(id), "delete member " + id);
    }

    private MemberResponse setActive(long id, boolean active) {
        // One UPDATE: it waits for a borrow holding the member's lock, and a later borrow sees the new flag.
        if (memberRepository.setActive(id, active) == 0) {
            throw new ApiException(ErrorCode.MEMBER_NOT_FOUND);
        }
        return toResponse(memberRepository.findById(id).orElseThrow());
    }

    static MemberResponse toResponse(MemberEntity member) {
        return new MemberResponse(member.getId(), member.getFullName(), member.getEmail(), member.isActive(),
                member.getCreatedAt());
    }
}
