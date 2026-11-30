package az.library.management.mapper;

import az.library.management.model.entity.AuthorEntity;
import az.library.management.model.response.AuthorResponse;
import org.springframework.stereotype.Component;

/** Turns an author entity into the JSON response. */
@Component
public class AuthorMapper {

    public AuthorResponse toResponse(AuthorEntity author) {
        return new AuthorResponse(author.getId(), author.getFullName(), author.getCreatedAt());
    }
}
