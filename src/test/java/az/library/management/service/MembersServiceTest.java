package az.library.management.service;

import az.library.management.model.request.MemberCreateRequestV1;
import az.library.management.model.entity.MembersEntity;
import az.library.management.exceptions.ErrorCode;
import az.library.management.exceptions.ApiException;
import az.library.management.repository.MembersRepository;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * MembersService üçün unit test (Mockito ilə, verilənlər bazası olmadan). E-poçtun kiçik hərfə çevrilməsini və
 * təkrarlanan e-poçtun rədd edilməsini yoxlayır.
 */
class MembersServiceTest {

    private final MembersRepository repository = mock(MembersRepository.class);
    private final MembersService service = new MembersService(repository,
            Clock.fixed(Instant.parse("2026-11-16T10:00:00Z"), ZoneOffset.UTC));

    private static DataIntegrityViolationException violation(String constraint) {
        return new DataIntegrityViolationException("could not execute statement",
                new ConstraintViolationException("violation", new SQLException("dup", "23505"), constraint));
    }

    @Test
    void emailIsNormalisedToLowerCaseBeforeTheDuplicateCheckAndInsert() {
        when(repository.saveAndFlush(any(MembersEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        service.create(new MemberCreateRequestV1("  Aysel Məmmədova ", "Aysel@Example.AZ"));

        verify(repository).existsByEmail("aysel@example.az");
        ArgumentCaptor<MembersEntity> saved = ArgumentCaptor.forClass(MembersEntity.class);
        verify(repository).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getEmail()).isEqualTo("aysel@example.az");
        assertThat(saved.getValue().getFullName()).isEqualTo("Aysel Məmmədova");
    }

    @Test
    void existingEmailIs409WithoutInsert() {
        when(repository.existsByEmail("a@b.az")).thenReturn(true);

        assertThatThrownBy(() -> service.create(new MemberCreateRequestV1("A", "a@b.az")))
                .extracting(e -> ((ApiException) e).getErrorCode())
                .isEqualTo(ErrorCode.MEMBER_EMAIL_ALREADY_EXISTS);
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void raceOnTheNamedEmailConstraintIsTranslatedTo409() {
        when(repository.saveAndFlush(any(MembersEntity.class))).thenThrow(violation("uq_member_email"));

        assertThatThrownBy(() -> service.create(new MemberCreateRequestV1("A", "a@b.az")))
                .extracting(e -> ((ApiException) e).getErrorCode())
                .isEqualTo(ErrorCode.MEMBER_EMAIL_ALREADY_EXISTS);
    }

    @Test
    void anyOtherIntegrityViolationStaysAnInfrastructureError() {
        when(repository.saveAndFlush(any(MembersEntity.class))).thenThrow(violation("ck_member_email_lower"));

        assertThatThrownBy(() -> service.create(new MemberCreateRequestV1("A", "a@b.az")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
