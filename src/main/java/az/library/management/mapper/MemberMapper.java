package az.library.management.mapper;

import az.library.management.model.entity.MemberEntity;
import az.library.management.model.response.MemberResponse;
import org.springframework.stereotype.Component;

/** Turns a member entity into the JSON response. */
@Component
public class MemberMapper {

    public MemberResponse toResponse(MemberEntity member) {
        return new MemberResponse(member.getId(), member.getFullName(), member.getEmail(), member.isActive(),
                member.getCreatedAt());
    }
}
