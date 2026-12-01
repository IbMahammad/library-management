package az.library.management.service;

import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.mapper.MemberMapper;
import az.library.management.model.entity.MemberEntity;
import az.library.management.model.request.MemberCreateRequest;
import az.library.management.model.request.MemberPatchRequest;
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
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.Locale;

/**
 * Member administration: register, search, edit, deactivate and delete members. E-mails are stored lower-case, so the
 * unique constraint {@code uq_member_email} is case-insensitive; GlobalExceptionHandler maps a violation to
 * 409 MEMBER_EMAIL_ALREADY_EXISTS.
 *
 * <p>Edit, deactivate, reactivate and delete load the member with {@code findByIdForUpdate} (the same lock a borrow
 * takes). Hibernate writes every column of a changed entity, so without the lock an edit could undo a concurrent
 * deactivation.
 */
@Service
@RequiredArgsConstructor
public class MemberService {

    private final MemberRepository memberRepository;
    private final LoanRepository loanRepository;
    private final Clock clock;
    private final MemberMapper memberMapper;

    @Transactional
    public MemberResponse create(MemberCreateRequest request) {
        MemberEntity member = new MemberEntity(request.fullName().strip(), request.email().toLowerCase(Locale.ROOT),
                clock.instant());
        return memberMapper.toResponse(memberRepository.saveAndFlush(member));
    }

    @Transactional(readOnly = true)
    public MemberResponse get(long id) {
        return memberMapper.toResponse(findMember(id));
    }

    /** The member record of the logged-in MEMBER. */
    @Transactional(readOnly = true)
    public MemberResponse me(CurrentUser user) {
        if (user.memberId() == null) {
            throw new ApiException(ErrorCode.MEMBER_NOT_FOUND);
        }
        return get(user.memberId());
    }

    /** {@code query} matches the full name or e-mail; a blank query lists every member. */
    @Transactional(readOnly = true)
    public PageResponse<MemberResponse> search(String query, Boolean active, Pageable pageable) {
        Page<MemberEntity> page;
        if (query == null || query.isBlank()) {
            page = memberRepository.findAllFiltered(active, PageResponse.orderedById(pageable));
        } else {
            page = memberRepository.search(query.strip(), active, PageResponse.orderedById(pageable));
        }
        return PageResponse.from(page, memberMapper::toResponse);
    }

    @Transactional
    public MemberResponse update(long id, MemberUpdateRequest request) {
        MemberEntity member = lockMember(id);
        member.changeDetails(request.fullName().strip(), request.email().toLowerCase(Locale.ROOT));
        return memberMapper.toResponse(memberRepository.saveAndFlush(member));
    }

    /**
     * Changes only the fields that are not null in the request (see {@link MemberPatchRequest}). Same lock and e-mail
     * rule as {@link #update}; the active flag is never touched.
     */
    @Transactional
    public MemberResponse patch(long id, MemberPatchRequest request) {
        MemberEntity member = lockMember(id);
        String fullName = member.getFullName();
        if (request.fullName() != null) {
            fullName = request.fullName().strip();
        }
        String email = member.getEmail();
        if (request.email() != null) {
            email = request.email().toLowerCase(Locale.ROOT);
        }
        member.changeDetails(fullName, email);
        return memberMapper.toResponse(memberRepository.saveAndFlush(member));
    }

    @Transactional
    public MemberResponse deactivate(long id) {
        MemberEntity member = lockMember(id);
        member.deactivate();
        return memberMapper.toResponse(memberRepository.saveAndFlush(member));
    }

    @Transactional
    public MemberResponse reactivate(long id) {
        MemberEntity member = lockMember(id);
        member.activate();
        return memberMapper.toResponse(memberRepository.saveAndFlush(member));
    }

    /**
     * Only a member without loans can be deleted; otherwise they must be deactivated. If a loan is created at the same
     * moment, the foreign key fk_loan_member stops the delete and the client still gets 409. The row is locked first,
     * so a second delete of the same member at the same moment waits and then answers 404 instead of 500.
     */
    @Transactional
    public void delete(long id) {
        MemberEntity member = lockMember(id);
        if (loanRepository.existsByMemberId(id)) {
            throw new ApiException(ErrorCode.MEMBER_HAS_HISTORY);
        }
        memberRepository.delete(member);
        // Flush now, so a foreign-key error is raised inside this method and not later during the commit.
        memberRepository.flush();
    }

    private MemberEntity findMember(long id) {
        return memberRepository.findById(id).orElseThrow(() -> new ApiException(ErrorCode.MEMBER_NOT_FOUND));
    }

    private MemberEntity lockMember(long id) {
        return memberRepository.findByIdForUpdate(id).orElseThrow(() -> new ApiException(ErrorCode.MEMBER_NOT_FOUND));
    }
}
