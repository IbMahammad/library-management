package az.library.management.service;

import az.library.management.model.request.MemberCreateRequestV1;
import az.library.management.model.response.MemberResponseV1;
import az.library.management.model.response.PageResponse;
import az.library.management.model.entity.MembersEntity;
import az.library.management.exceptions.MemberEmailAlreadyExistsException;
import az.library.management.exceptions.MemberNotFoundException;
import az.library.management.repository.MembersRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.Locale;

/**
 * Üzvlər üçün biznes məntiqini saxlayan servis qatı: üzv yaradır, id ilə tapır və siyahını qaytarır. E-poçtu kiçik
 * hərflə saxlayır və təkrarlanan e-poçtu 409 xətası ilə rədd edir.
 */
@Service
public class MembersService {

    static final String EMAIL_UNIQUE_CONSTRAINT = "uq_member_email";

    private final MembersRepository memberRepository;
    private final Clock clock;

    public MembersService(MembersRepository memberRepository, Clock clock) {
        this.memberRepository = memberRepository;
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
        try {
            return toResponse(memberRepository.saveAndFlush(member));
        } catch (DataIntegrityViolationException e) {
            if (ConstraintViolations.isViolationOf(e, EMAIL_UNIQUE_CONSTRAINT)) {
                throw new MemberEmailAlreadyExistsException(email);
            }
            throw e;
        }
    }

    @Transactional(readOnly = true)
    public MemberResponseV1 get(long id) {
        return memberRepository.findById(id)
                .map(MembersService::toResponse)
                .orElseThrow(() -> new MemberNotFoundException(id));
    }

    @Transactional(readOnly = true)
    public PageResponse<MemberResponseV1> list(Pageable pageable) {
        return PageResponse.from(memberRepository.findAll(pageable), MembersService::toResponse);
    }

    static MemberResponseV1 toResponse(MembersEntity member) {
        return new MemberResponseV1(member.getId(), member.getFullName(), member.getEmail(), member.getCreatedAt());
    }
}
