package az.library.management.service;

import az.library.management.exceptions.MemberEmailAlreadyExistsException;
import az.library.management.exceptions.MemberHasHistoryException;
import az.library.management.exceptions.MemberNotFoundException;
import az.library.management.model.entity.MembersEntity;
import az.library.management.model.request.MemberCreateRequestV1;
import az.library.management.model.request.MemberUpdateRequestV1;
import az.library.management.model.response.MemberResponseV1;
import az.library.management.model.response.PageResponse;
import az.library.management.repository.LoansRepository;
import az.library.management.repository.MembersRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.Locale;

/**
 * Üzvlər üçün biznes məntiqini saxlayan servis qatı: üzv yaradır, axtarır, məlumatını dəyişir, deaktiv edir və
 * tarixçəsi olmayan üzvü silir. E-poçtu kiçik hərflə saxlayır və təkrarlanan e-poçtu 409 xətası ilə rədd edir.
 *
 * <p>Every administrative change locks the member row first (the same lock a borrow takes), so it never interleaves
 * with a borrow by the same member.
 */
@Service
public class MembersService {

    static final String EMAIL_UNIQUE_CONSTRAINT = "uq_member_email";

    private final MembersRepository memberRepository;
    private final LoansRepository loanRepository;
    private final Clock clock;

    public MembersService(MembersRepository memberRepository, LoansRepository loanRepository, Clock clock) {
        this.memberRepository = memberRepository;
        this.loanRepository = loanRepository;
        this.clock = clock;
    }

    /**
     * Emails are stored lower-cased, so uniqueness is case-insensitive. Validation allows only printable ASCII without
     * spaces in an email, so lower-casing never changes its length.
     */
    @Transactional
    public MemberResponseV1 create(MemberCreateRequestV1 request) {
        String email = request.email().toLowerCase(Locale.ROOT);
        if (memberRepository.existsByEmail(email)) {
            throw new MemberEmailAlreadyExistsException(email);
        }
        MembersEntity member = new MembersEntity(request.fullName().strip(), email, clock.instant());
        return saveWithUniqueEmail(member, email);
    }

    @Transactional(readOnly = true)
    public MemberResponseV1 get(long id) {
        return memberRepository.findById(id)
                .map(MembersService::toResponse)
                .orElseThrow(() -> new MemberNotFoundException(id));
    }

    /** {@code query} matches the full name or e-mail; {@code null} filters are not applied. */
    @Transactional(readOnly = true)
    public PageResponse<MemberResponseV1> search(String query, Boolean active, Pageable pageable) {
        return PageResponse.from(memberRepository.search(LikePatterns.contains(query), active, pageable),
                MembersService::toResponse);
    }

    /** Replaces the full name and e-mail. The active flag is never written here. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public MemberResponseV1 update(long id, MemberUpdateRequestV1 request) {
        memberRepository.lockById(id).orElseThrow(() -> new MemberNotFoundException(id));
        String email = request.email().toLowerCase(Locale.ROOT);
        if (memberRepository.existsByEmailAndIdNot(email, id)) {
            throw new MemberEmailAlreadyExistsException(email);
        }
        // Loaded only now, after the lock, so the entity is the latest committed version.
        MembersEntity member = memberRepository.findById(id).orElseThrow();
        member.changeDetails(request.fullName().strip(), email);
        return saveWithUniqueEmail(member, email);
    }

    /** An inactive member cannot borrow, but can still return; the e-mail stays reserved. Repeating it is harmless. */
    @Transactional
    public MemberResponseV1 deactivate(long id) {
        return setActive(id, false);
    }

    @Transactional
    public MemberResponseV1 reactivate(long id) {
        return setActive(id, true);
    }

    /** Deletes a member registered by mistake. A member with any loan must be deactivated instead. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(long id) {
        // With the member locked, no borrow by them can start, so the check stays true until commit.
        memberRepository.lockById(id).orElseThrow(() -> new MemberNotFoundException(id));
        if (loanRepository.existsByMemberId(id)) {
            throw new MemberHasHistoryException(id);
        }
        try {
            RowCounts.requireExactlyOne(memberRepository.deleteMember(id), "delete member " + id);
        } catch (DataIntegrityViolationException e) {
            // Backstop: the FK RESTRICT constraint rejects the delete if a loan appeared despite the lock (only a
            // writer that skips the member lock could do that).
            if (ConstraintViolations.isReferencedRowViolation(e)) {
                throw new MemberHasHistoryException(id);
            }
            throw e;
        }
    }

    private MemberResponseV1 setActive(long id, boolean active) {
        // One UPDATE: it waits for any borrow holding the member's lock, and a borrow started later sees the new flag.
        if (memberRepository.setActive(id, active) == 0) {
            throw new MemberNotFoundException(id);
        }
        return toResponse(memberRepository.findById(id).orElseThrow());
    }

    private MemberResponseV1 saveWithUniqueEmail(MembersEntity member, String email) {
        try {
            return toResponse(memberRepository.saveAndFlush(member));
        } catch (DataIntegrityViolationException e) {
            // A concurrent request won the race between the exists check and this write.
            if (ConstraintViolations.isViolationOf(e, EMAIL_UNIQUE_CONSTRAINT)) {
                throw new MemberEmailAlreadyExistsException(email);
            }
            throw e;
        }
    }

    static MemberResponseV1 toResponse(MembersEntity member) {
        return new MemberResponseV1(member.getId(), member.getFullName(), member.getEmail(), member.isActive(),
                member.getCreatedAt());
    }
}
