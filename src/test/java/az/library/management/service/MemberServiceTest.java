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

/** Unit test for MemberService with mocked repositories. */
class MemberServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-16T10:00:00Z");
    private static final long ID = 7L;
    private final MemberRepository repository = mock(MemberRepository.class);
    private final LoanRepository loanRepository = mock(LoanRepository.class);
    private final MemberService service = new MemberService(repository, loanRepository, Clock.fixed(NOW, ZoneOffset.UTC),
            new MemberMapper());

    private static ErrorCode codeOf(Throwable e) {
        return ((ApiException) e).getErrorCode();
    }

    /** A stored active member, locked by findByIdForUpdate. */
    private MemberEntity lockedMember() {
        MemberEntity member = new MemberEntity("Old Name", "old@example.az", NOW);
        when(repository.findByIdForUpdate(ID)).thenReturn(Optional.of(member));
        when(repository.saveAndFlush(member)).thenReturn(member);
        return member;
    }

    @Test
    void emailIsStoredLowerCaseAndTheNameStripped() {
        when(repository.saveAndFlush(any(MemberEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        MemberResponse response = service.create(new MemberCreateRequest("  Aysel Məmmədova ", "Aysel@Example.AZ"));

        ArgumentCaptor<MemberEntity> saved = ArgumentCaptor.forClass(MemberEntity.class);
        verify(repository).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getEmail()).isEqualTo("aysel@example.az");
        assertThat(saved.getValue().getFullName()).isEqualTo("Aysel Məmmədova");
        assertThat(response.active()).as("new members are active").isTrue();
    }

    @Nested
    class Update {

        @Test
        void locksTheMemberAndStoresStrippedNameAndLowerCaseEmail() {
            lockedMember();

            MemberResponse response = service.update(ID, new MemberUpdateRequest(" New Name ", "New@Example.AZ"));

            verify(repository).findByIdForUpdate(ID);
            assertThat(response.fullName()).isEqualTo("New Name");
            assertThat(response.email()).isEqualTo("new@example.az");
        }

        @Test
        void editingAnInactiveMemberKeepsThemInactive() {
            MemberEntity member = lockedMember();
            member.deactivate();

            assertThat(service.update(ID, new MemberUpdateRequest("N", "n@example.az")).active()).isFalse();
        }

        @Test
        void unknownMemberIs404() {
            when(repository.findByIdForUpdate(ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.update(ID, new MemberUpdateRequest("N", "n@example.az")))
                    .extracting(MemberServiceTest::codeOf).isEqualTo(ErrorCode.MEMBER_NOT_FOUND);
            verify(repository, never()).saveAndFlush(any());
        }
    }

    @Nested
    class Patch {

        @Test
        void fullNameAloneIsChangedAndStrippedTheEmailStaysTheSame() {
            lockedMember();

            MemberResponse response = service.patch(ID, new MemberPatchRequest(" New Name ", null));

            verify(repository).findByIdForUpdate(ID);
            assertThat(response.fullName()).isEqualTo("New Name");
            assertThat(response.email()).isEqualTo("old@example.az");
        }

        @Test
        void emailAloneIsChangedAndStoredLowerCaseTheNameStaysTheSame() {
            lockedMember();

            MemberResponse response = service.patch(ID, new MemberPatchRequest(null, "New@Example.AZ"));

            assertThat(response.email()).isEqualTo("new@example.az");
            assertThat(response.fullName()).isEqualTo("Old Name");
        }

        @Test
        void emptyRequestChangesNothingButStillLocksTheMember() {
            lockedMember();

            MemberResponse response = service.patch(ID, new MemberPatchRequest(null, null));

            verify(repository).findByIdForUpdate(ID);
            assertThat(response.fullName()).isEqualTo("Old Name");
            assertThat(response.email()).isEqualTo("old@example.az");
            assertThat(response.active()).isTrue();
        }

        @Test
        void patchingAnInactiveMemberKeepsThemInactive() {
            MemberEntity member = lockedMember();
            member.deactivate();

            assertThat(service.patch(ID, new MemberPatchRequest("N", null)).active()).isFalse();
        }

        @Test
        void unknownMemberIs404() {
            when(repository.findByIdForUpdate(ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.patch(ID, new MemberPatchRequest("N", null)))
                    .extracting(MemberServiceTest::codeOf).isEqualTo(ErrorCode.MEMBER_NOT_FOUND);
            verify(repository, never()).saveAndFlush(any());
        }

        @Test
        void duplicateEmailErrorFromTheDatabaseIsNotSwallowed() {
            // uq_member_email raises it on flush; GlobalExceptionHandler turns it into 409 MEMBER_EMAIL_ALREADY_EXISTS
            // (checked end-to-end, also for a case-only difference, in PatchEndpointsIT).
            MemberEntity member = lockedMember();
            DataIntegrityViolationException duplicate = new DataIntegrityViolationException("uq_member_email");
            when(repository.saveAndFlush(member)).thenThrow(duplicate);

            assertThatThrownBy(() -> service.patch(ID, new MemberPatchRequest(null, "Taken@Example.az")))
                    .isSameAs(duplicate);
            assertThat(member.getEmail()).as("compared lower-case, like PUT").isEqualTo("taken@example.az");
        }
    }

    @Nested
    class DeactivateAndReactivate {

        @Test
        void deactivateLocksTheMemberAndClearsTheFlag() {
            lockedMember();

            assertThat(service.deactivate(ID).active()).isFalse();
            verify(repository).findByIdForUpdate(ID);
        }

        @Test
        void reactivateSetsTheFlag() {
            MemberEntity member = lockedMember();
            member.deactivate();

            assertThat(service.reactivate(ID).active()).isTrue();
        }

        @Test
        void deactivateAndReactivateOfUnknownMemberAre404() {
            when(repository.findByIdForUpdate(ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.deactivate(ID))
                    .extracting(MemberServiceTest::codeOf).isEqualTo(ErrorCode.MEMBER_NOT_FOUND);
            assertThatThrownBy(() -> service.reactivate(ID))
                    .extracting(MemberServiceTest::codeOf).isEqualTo(ErrorCode.MEMBER_NOT_FOUND);
        }
    }

    @Nested
    class Delete {

        private MemberEntity storedMember() {
            MemberEntity member = new MemberEntity("N", "n@example.az", NOW);
            when(repository.findByIdForUpdate(ID)).thenReturn(Optional.of(member));
            return member;
        }

        @Test
        void memberWithoutHistoryIsDeletedAndFlushed() {
            MemberEntity member = storedMember();

            service.delete(ID);

            InOrder order = inOrder(loanRepository, repository);
            order.verify(loanRepository).existsByMemberId(ID);
            order.verify(repository).delete(member);
            order.verify(repository).flush();
        }

        @Test
        void inactiveMemberWithoutHistoryCanBeDeleted() {
            MemberEntity member = storedMember();
            member.deactivate();

            service.delete(ID);

            verify(repository).delete(member);
        }

        @Test
        void memberWithLoansIs409AndNotDeleted() {
            storedMember();
            when(loanRepository.existsByMemberId(ID)).thenReturn(true);

            assertThatThrownBy(() -> service.delete(ID))
                    .extracting(MemberServiceTest::codeOf).isEqualTo(ErrorCode.MEMBER_HAS_HISTORY);
            verify(repository, never()).delete(any());
        }

        @Test
        void unknownMemberIs404WithoutHistoryCheckOrDelete() {
            when(repository.findByIdForUpdate(ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.delete(ID))
                    .extracting(MemberServiceTest::codeOf).isEqualTo(ErrorCode.MEMBER_NOT_FOUND);
            verify(loanRepository, never()).existsByMemberId(anyLong());
            verify(repository, never()).delete(any());
        }
    }

    @Nested
    class Search {

        private final PageRequest pageable = PageRequest.of(0, 20, Sort.by("id"));

        @Test
        void queryIsOnlyStrippedAndActiveIsPassedThrough() {
            MemberEntity member = new MemberEntity("Aysel", "aysel@example.az", NOW);
            when(repository.search(any(), any(), any())).thenReturn(new PageImpl<>(List.of(member), pageable, 1));

            PageResponse<MemberResponse> page = service.search("  AYSEL ", true, pageable);

            verify(repository).search("AYSEL", true, pageable);
            assertThat(page.totalElements()).isEqualTo(1);
        }

        @ParameterizedTest
        @ValueSource(strings = {"", "   "})
        void blankOrMissingQueryListsWithoutTextFilter(String q) {
            when(repository.findAllFiltered(any(), any())).thenReturn(new PageImpl<>(List.of(), pageable, 0));

            service.search(q, false, pageable);
            service.search(null, null, pageable);

            verify(repository).findAllFiltered(false, pageable);
            verify(repository).findAllFiltered(null, pageable);
            verify(repository, never()).search(any(), any(), any());
        }
    }
}
