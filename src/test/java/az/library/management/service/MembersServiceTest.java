package az.library.management.service;

import az.library.management.model.request.MemberCreateRequestV1;
import az.library.management.model.entity.MembersEntity;
import az.library.management.exceptions.ErrorCode;
import az.library.management.exceptions.ApiException;
import az.library.management.model.request.MemberUpdateRequestV1;
import az.library.management.model.response.MemberResponseV1;
import az.library.management.model.response.PageResponse;
import az.library.management.repository.LoansRepository;
import az.library.management.repository.MembersRepository;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * MembersService üçün unit test (Mockito ilə, verilənlər bazası olmadan). E-poçtun kiçik hərfə çevrilməsini,
 * təkrarlanan e-poçtun rədd edilməsini, redaktə, deaktivasiya, silmə və axtarışı yoxlayır.
 */
class MembersServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-16T10:00:00Z");
    private static final long ID = 7L;
    private final MembersRepository repository = mock(MembersRepository.class);
    private final LoansRepository loanRepository = mock(LoansRepository.class);
    private final MembersService service = new MembersService(repository, loanRepository, Clock.fixed(NOW, ZoneOffset.UTC));

    private static DataIntegrityViolationException violation(String constraint) {
        return new DataIntegrityViolationException("could not execute statement",
                new ConstraintViolationException("violation", new SQLException("dup", "23505"), constraint));
    }

    private static ErrorCode codeOf(Throwable e) {
        return ((ApiException) e).getErrorCode();
    }

    private void memberIsLocked() {
        when(repository.lockById(ID)).thenReturn(Optional.of(true));
    }

    @Test
    void emailIsNormalisedToLowerCaseBeforeTheDuplicateCheckAndInsert() {
        when(repository.saveAndFlush(any(MembersEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        MemberResponseV1 response = service.create(new MemberCreateRequestV1("  Aysel Məmmədova ", "Aysel@Example.AZ"));

        verify(repository).existsByEmail("aysel@example.az");
        ArgumentCaptor<MembersEntity> saved = ArgumentCaptor.forClass(MembersEntity.class);
        verify(repository).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getEmail()).isEqualTo("aysel@example.az");
        assertThat(saved.getValue().getFullName()).isEqualTo("Aysel Məmmədova");
        assertThat(response.active()).as("new members are active").isTrue();
    }

    @Test
    void existingEmailIs409WithoutInsert() {
        when(repository.existsByEmail("a@b.az")).thenReturn(true);

        assertThatThrownBy(() -> service.create(new MemberCreateRequestV1("A", "a@b.az")))
                .extracting(MembersServiceTest::codeOf)
                .isEqualTo(ErrorCode.MEMBER_EMAIL_ALREADY_EXISTS);
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void raceOnTheNamedEmailConstraintIsTranslatedTo409() {
        when(repository.saveAndFlush(any(MembersEntity.class))).thenThrow(violation("uq_member_email"));

        assertThatThrownBy(() -> service.create(new MemberCreateRequestV1("A", "a@b.az")))
                .extracting(MembersServiceTest::codeOf)
                .isEqualTo(ErrorCode.MEMBER_EMAIL_ALREADY_EXISTS);
    }

    @Test
    void anyOtherIntegrityViolationStaysAnInfrastructureError() {
        when(repository.saveAndFlush(any(MembersEntity.class))).thenThrow(violation("ck_member_email_lower"));

        assertThatThrownBy(() -> service.create(new MemberCreateRequestV1("A", "a@b.az")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Nested
    class Update {

        private final MembersEntity stored = new MembersEntity("Old Name", "old@example.az", NOW);

        @Test
        void locksBeforeLoadingAndExcludesItsOwnIdFromTheEmailCheck() {
            memberIsLocked();
            when(repository.findById(ID)).thenReturn(Optional.of(stored));
            when(repository.saveAndFlush(stored)).thenReturn(stored);

            MemberResponseV1 response = service.update(ID, new MemberUpdateRequestV1(" New Name ", "New@Example.AZ"));

            InOrder order = inOrder(repository);
            order.verify(repository).lockById(ID);
            order.verify(repository).existsByEmailAndIdNot("new@example.az", ID);
            order.verify(repository).findById(ID);
            order.verify(repository).saveAndFlush(stored);
            verify(repository, never()).existsByEmail(any());
            assertThat(response.fullName()).isEqualTo("New Name");
            assertThat(response.email()).isEqualTo("new@example.az");
        }

        @Test
        void editingAnInactiveMemberIsAllowedAndKeepsThemInactive() {
            when(repository.lockById(ID)).thenReturn(Optional.of(false));
            MembersEntity inactive = mock(MembersEntity.class);
            when(inactive.isActive()).thenReturn(false);
            when(repository.findById(ID)).thenReturn(Optional.of(inactive));
            when(repository.saveAndFlush(inactive)).thenReturn(inactive);

            MemberResponseV1 response = service.update(ID, new MemberUpdateRequestV1("A", "a@b.az"));

            verify(inactive).changeDetails("A", "a@b.az");
            verify(repository, never()).setActive(anyLong(), org.mockito.ArgumentMatchers.anyBoolean());
            assertThat(response.active()).isFalse();
        }

        @Test
        void emailOfAnotherMemberIs409WithoutWriting() {
            memberIsLocked();
            when(repository.existsByEmailAndIdNot("a@b.az", ID)).thenReturn(true);

            assertThatThrownBy(() -> service.update(ID, new MemberUpdateRequestV1("A", "A@B.az")))
                    .extracting(MembersServiceTest::codeOf)
                    .isEqualTo(ErrorCode.MEMBER_EMAIL_ALREADY_EXISTS);
            verify(repository, never()).findById(anyLong());
            verify(repository, never()).saveAndFlush(any());
        }

        @Test
        void raceOnTheEmailConstraintIs409() {
            memberIsLocked();
            when(repository.findById(ID)).thenReturn(Optional.of(stored));
            when(repository.saveAndFlush(stored)).thenThrow(violation("uq_member_email"));

            assertThatThrownBy(() -> service.update(ID, new MemberUpdateRequestV1("A", "a@b.az")))
                    .isInstanceOf(ApiException.class)
                    .extracting(MembersServiceTest::codeOf)
                    .isEqualTo(ErrorCode.MEMBER_EMAIL_ALREADY_EXISTS);
        }

        @Test
        void otherIntegrityViolationIsRethrown() {
            memberIsLocked();
            when(repository.findById(ID)).thenReturn(Optional.of(stored));
            when(repository.saveAndFlush(stored)).thenThrow(violation("ck_member_email_lower_case"));

            assertThatThrownBy(() -> service.update(ID, new MemberUpdateRequestV1("A", "a@b.az")))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }

        @Test
        void unknownMemberIs404WithoutAnyFurtherQuery() {
            when(repository.lockById(ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.update(ID, new MemberUpdateRequestV1("A", "a@b.az")))
                    .extracting(MembersServiceTest::codeOf)
                    .isEqualTo(ErrorCode.MEMBER_NOT_FOUND);
            verify(repository, never()).existsByEmailAndIdNot(any(), anyLong());
            verify(repository, never()).saveAndFlush(any());
        }
    }

    @Nested
    class DeactivateAndReactivate {

        private MembersEntity reloaded(boolean active) {
            MembersEntity member = mock(MembersEntity.class);
            when(member.getId()).thenReturn(ID);
            when(member.isActive()).thenReturn(active);
            return member;
        }

        @Test
        void deactivateClearsTheFlagAndReturnsTheReloadedMember() {
            MembersEntity member = reloaded(false);
            when(repository.setActive(ID, false)).thenReturn(1);
            when(repository.findById(ID)).thenReturn(Optional.of(member));

            MemberResponseV1 response = service.deactivate(ID);

            InOrder order = inOrder(repository);
            order.verify(repository).setActive(ID, false);
            order.verify(repository).findById(ID);
            assertThat(response.active()).isFalse();
            assertThat(response.id()).isEqualTo(ID);
        }

        @Test
        void reactivateSetsTheFlag() {
            MembersEntity member = reloaded(true);
            when(repository.setActive(ID, true)).thenReturn(1);
            when(repository.findById(ID)).thenReturn(Optional.of(member));

            assertThat(service.reactivate(ID).active()).isTrue();
            verify(repository).setActive(ID, true);
        }

        @Test
        void deactivateOfUnknownMemberIs404() {
            when(repository.setActive(ID, false)).thenReturn(0);

            assertThatThrownBy(() -> service.deactivate(ID))
                    .extracting(MembersServiceTest::codeOf)
                    .isEqualTo(ErrorCode.MEMBER_NOT_FOUND);
            verify(repository, never()).findById(anyLong());
        }

        @Test
        void reactivateOfUnknownMemberIs404() {
            when(repository.setActive(ID, true)).thenReturn(0);

            assertThatThrownBy(() -> service.reactivate(ID))
                    .extracting(MembersServiceTest::codeOf)
                    .isEqualTo(ErrorCode.MEMBER_NOT_FOUND);
            verify(repository, never()).findById(anyLong());
        }
    }

    @Nested
    class Delete {

        @Test
        void memberWithoutHistoryIsDeletedAfterTheLock() {
            memberIsLocked();
            when(repository.deleteMember(ID)).thenReturn(1);

            service.delete(ID);

            InOrder order = inOrder(repository, loanRepository);
            order.verify(repository).lockById(ID);
            order.verify(loanRepository).existsByMemberId(ID);
            order.verify(repository).deleteMember(ID);
        }

        @Test
        void inactiveMemberWithoutHistoryCanBeDeleted() {
            when(repository.lockById(ID)).thenReturn(Optional.of(false));
            when(repository.deleteMember(ID)).thenReturn(1);

            service.delete(ID);

            verify(repository).deleteMember(ID);
        }

        @Test
        void memberWithLoansIs409AndNotDeleted() {
            memberIsLocked();
            when(loanRepository.existsByMemberId(ID)).thenReturn(true);

            assertThatThrownBy(() -> service.delete(ID))
                    .extracting(MembersServiceTest::codeOf)
                    .isEqualTo(ErrorCode.MEMBER_HAS_HISTORY);
            verify(repository, never()).deleteMember(anyLong());
        }

        @Test
        void unknownMemberIs404WithoutHistoryCheckOrDelete() {
            when(repository.lockById(ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.delete(ID))
                    .extracting(MembersServiceTest::codeOf)
                    .isEqualTo(ErrorCode.MEMBER_NOT_FOUND);
            verify(loanRepository, never()).existsByMemberId(anyLong());
            verify(repository, never()).deleteMember(anyLong());
        }

        /** ON DELETE RESTRICT raises 23001, for which Hibernate reports no constraint name. */
        @Test
        void foreignKeyBackstopIsTranslatedTo409() {
            memberIsLocked();
            when(repository.deleteMember(ID)).thenThrow(new DataIntegrityViolationException("could not execute statement",
                    new ConstraintViolationException("violation", new SQLException("restrict", "23001"), null)));

            assertThatThrownBy(() -> service.delete(ID))
                    .isInstanceOf(ApiException.class)
                    .extracting(MembersServiceTest::codeOf)
                    .isEqualTo(ErrorCode.MEMBER_HAS_HISTORY);
        }

        @Test
        void otherIntegrityViolationIsRethrown() {
            memberIsLocked();
            DataIntegrityViolationException other = violation("fk_loan_book");
            when(repository.deleteMember(ID)).thenThrow(other);

            assertThatThrownBy(() -> service.delete(ID)).isSameAs(other);
        }

        @Test
        void ignoredDeleteCountIsAnInvariantBreachNotABusinessError() {
            memberIsLocked();
            when(repository.deleteMember(ID)).thenReturn(0);

            assertThatThrownBy(() -> service.delete(ID))
                    .isInstanceOf(IllegalStateException.class)
                    .isNotInstanceOf(ApiException.class);
        }
    }

    @Nested
    class Search {

        private final PageRequest pageable = PageRequest.of(1, 5, Sort.by("id"));

        @Test
        void queryBecomesAnEscapedLowerCasePatternAndActiveIsPassedThrough() {
            MembersEntity member = new MembersEntity("Aysel", "aysel_1@example.az", NOW);
            when(repository.search(any(), any(), any())).thenReturn(new PageImpl<>(List.of(member), pageable, 6));

            PageResponse<MemberResponseV1> page = service.search(" AYSEL_1% ", true, pageable);

            verify(repository).search("%aysel\\_1\\%%", true, pageable);
            assertThat(page.content()).extracting(MemberResponseV1::email).containsExactly("aysel_1@example.az");
            assertThat(page.page()).isEqualTo(1);
            assertThat(page.size()).isEqualTo(5);
            assertThat(page.totalElements()).isEqualTo(6);
            assertThat(page.totalPages()).isEqualTo(2);
        }

        @ParameterizedTest
        @ValueSource(strings = {"", "  "})
        void blankQueryMeansNoTextFilter(String q) {
            when(repository.search(any(), any(), any())).thenReturn(new PageImpl<>(List.of(), pageable, 0));

            service.search(q, false, pageable);

            verify(repository).search(null, false, pageable);
        }

        @Test
        void nullFiltersArePassedAsNull() {
            when(repository.search(any(), any(), any())).thenReturn(new PageImpl<>(List.of(), pageable, 0));

            service.search(null, null, pageable);

            verify(repository).search(null, null, pageable);
        }
    }
}
