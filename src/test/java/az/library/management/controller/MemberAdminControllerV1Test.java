package az.library.management.controller;

import az.library.management.exceptions.MemberEmailAlreadyExistsException;
import az.library.management.exceptions.MemberHasHistoryException;
import az.library.management.exceptions.MemberNotFoundException;
import az.library.management.model.request.MemberUpdateRequestV1;
import az.library.management.model.response.MemberResponseV1;
import az.library.management.model.response.PageResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Üzvün inzibati əməliyyatları (redaktə, deaktivasiya, silmə, axtarış) üçün web-slice testi: servis mock edilir.
 */
class MemberAdminControllerV1Test extends WebSliceTestBase {

    private static final Instant CREATED = Instant.parse("2026-11-16T08:30:00Z");
    private static final MemberResponseV1 MEMBER = new MemberResponseV1(7L, "Aysel Məmmədova", "aysel@example.az", true,
            CREATED);
    private static final MemberResponseV1 INACTIVE = new MemberResponseV1(7L, "Aysel Məmmədova", "aysel@example.az", false,
            CREATED);

    // ------------------------------------------------------------------------------------------ PUT /members/{id}

    @Test
    void updateReturns200WithMemberAndPassesExactRequest() throws Exception {
        given(memberService.update(eq(7L), any())).willReturn(MEMBER);

        mvc.perform(put("/api/v1/members/7").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"Aysel Məmmədova\",\"email\":\"Aysel@Example.az\"}"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().doesNotExist("Location"))
                .andExpect(jsonPath("$.id").value(7))
                .andExpect(jsonPath("$.fullName").value("Aysel Məmmədova"))
                .andExpect(jsonPath("$.email").value("aysel@example.az"))
                .andExpect(jsonPath("$.active").value(true));

        verify(memberService).update(7L, new MemberUpdateRequestV1("Aysel Məmmədova", "Aysel@Example.az"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"fullName\":\"\",\"email\":\"a@b.az\"}|fullName",
            "{\"fullName\":\"  \",\"email\":\"a@b.az\"}|fullName",
            "{\"email\":\"a@b.az\"}|fullName",
            "{\"fullName\":\"A\"}|email",
            "{\"fullName\":\"A\",\"email\":\"\"}|email",
            "{\"fullName\":\"A\",\"email\":\"not-an-email\"}|email",
            "{\"fullName\":\"A\",\"email\":\"a b@c.az\"}|email"
    })
    void updateRejectsInvalidFields(String spec) throws Exception {
        String[] parts = spec.split("\\|");
        MvcResult result = mvc.perform(put("/api/v1/members/7").contentType(MediaType.APPLICATION_JSON).content(parts[0]))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[*].field", hasItem(parts[1])))
                .andReturn();
        assertNoLeak(result);
        verify(memberService, never()).update(anyLong(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"active", "id", "createdAt", "role"})
    void updateRejectsServerOwnedAndUnknownProperties(String property) throws Exception {
        String value = property.equals("active") ? "false" : "\"x\"";
        MvcResult result = mvc.perform(put("/api/v1/members/7").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"A\",\"email\":\"a@b.az\",\"" + property + "\":" + value + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"))
                .andExpect(jsonPath("$.errors[0].field").value(property))
                .andReturn();
        assertNoLeak(result);
        verify(memberService, never()).update(anyLong(), any());
    }

    @Test
    void updateOfUnknownMemberIs404() throws Exception {
        given(memberService.update(eq(9L), any())).willThrow(new MemberNotFoundException(9L));

        MvcResult result = mvc.perform(put("/api/v1/members/9").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"A\",\"email\":\"a@b.az\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MEMBER_NOT_FOUND"))
                .andExpect(jsonPath("$.detail").value("Üzv tapılmadı"))
                .andReturn();
        assertNoLeak(result);
    }

    @Test
    void updateWithTakenEmailIs409() throws Exception {
        given(memberService.update(eq(7L), any())).willThrow(new MemberEmailAlreadyExistsException("a@b.az"));

        MvcResult result = mvc.perform(put("/api/v1/members/7").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"A\",\"email\":\"a@b.az\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MEMBER_EMAIL_ALREADY_EXISTS"))
                .andExpect(jsonPath("$.detail").value("Bu e-poçt ünvanı ilə üzv artıq mövcuddur"))
                .andReturn();
        assertNoLeak(result);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "seven"})
    void updateWithInvalidPathIdIsInvalidParameter(String id) throws Exception {
        mvc.perform(put("/api/v1/members/" + id).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"A\",\"email\":\"a@b.az\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.errors[0].field").value("id"));
        verify(memberService, never()).update(anyLong(), any());
    }

    // ------------------------------------------------------------------------------------------ deactivate / reactivate

    @Test
    void deactivateReturns200WithInactiveMember() throws Exception {
        given(memberService.deactivate(7L)).willReturn(INACTIVE);

        mvc.perform(post("/api/v1/members/7/deactivate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(7))
                .andExpect(jsonPath("$.active").value(false));
        verify(memberService).deactivate(7L);
    }

    @Test
    void reactivateReturns200WithActiveMember() throws Exception {
        given(memberService.reactivate(7L)).willReturn(MEMBER);

        mvc.perform(post("/api/v1/members/7/reactivate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(true));
        verify(memberService).reactivate(7L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"deactivate", "reactivate"})
    void deactivateAndReactivateOfUnknownMemberAre404(String action) throws Exception {
        given(memberService.deactivate(9L)).willThrow(new MemberNotFoundException(9L));
        given(memberService.reactivate(9L)).willThrow(new MemberNotFoundException(9L));

        MvcResult result = mvc.perform(post("/api/v1/members/9/" + action))
                .andExpect(status().isNotFound())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("MEMBER_NOT_FOUND"))
                .andReturn();
        assertNoLeak(result);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0/deactivate", "x/deactivate", "-2/reactivate"})
    void deactivateAndReactivateWithInvalidIdAreInvalidParameter(String path) throws Exception {
        mvc.perform(post("/api/v1/members/" + path))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.errors[0].field").value("id"));
        verify(memberService, never()).deactivate(anyLong());
        verify(memberService, never()).reactivate(anyLong());
    }

    // ------------------------------------------------------------------------------------------ DELETE /members/{id}

    @Test
    void deleteReturns204WithEmptyBody() throws Exception {
        mvc.perform(delete("/api/v1/members/7"))
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));
        verify(memberService).delete(7L);
    }

    @Test
    void deleteOfMemberWithHistoryIs409InBothLanguages() throws Exception {
        willThrow(new MemberHasHistoryException(7L)).given(memberService).delete(7L);

        MvcResult result = mvc.perform(delete("/api/v1/members/7"))
                .andExpect(status().isConflict())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("MEMBER_HAS_HISTORY"))
                .andExpect(jsonPath("$.detail")
                        .value("Üzvün götürmə tarixçəsi var, ona görə silinə bilməz. Üzvü deaktiv edin"))
                .andReturn();
        assertNoLeak(result);

        mvc.perform(delete("/api/v1/members/7").header("Accept-Language", "en"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value("The member has loan history and cannot be deleted. Deactivate the member instead"));
    }

    @Test
    void deleteOfUnknownMemberIs404() throws Exception {
        willThrow(new MemberNotFoundException(9L)).given(memberService).delete(9L);

        mvc.perform(delete("/api/v1/members/9"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MEMBER_NOT_FOUND"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "abc"})
    void deleteWithInvalidIdIsInvalidParameter(String id) throws Exception {
        mvc.perform(delete("/api/v1/members/" + id))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.errors[0].field").value("id"));
        verify(memberService, never()).delete(anyLong());
    }

    // ------------------------------------------------------------------------------------------ GET /members?q=&active=

    @Test
    void searchPassesQueryActiveFilterAndIdAscendingPaging() throws Exception {
        given(memberService.search(any(), any(), any())).willReturn(new PageResponse<>(List.of(INACTIVE), 0, 10, 1, 1));

        mvc.perform(get("/api/v1/members").param("q", "aysel_").param("active", "false").param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].active").value(false))
                .andExpect(jsonPath("$.size").value(10));

        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
        verify(memberService).search(eq("aysel_"), eq(Boolean.FALSE), captor.capture());
        assertThat(captor.getValue().getPageNumber()).isZero();
        assertThat(captor.getValue().getPageSize()).isEqualTo(10);
        assertThat(captor.getValue().getSort()).isEqualTo(Sort.by(Sort.Direction.ASC, "id"));
    }

    @Test
    void searchWithoutFiltersPassesNulls() throws Exception {
        given(memberService.search(any(), any(), any())).willReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        mvc.perform(get("/api/v1/members").param("active", "true")).andExpect(status().isOk());
        verify(memberService).search(isNull(), eq(Boolean.TRUE), any());
    }

    @Test
    void searchWithTooLongQueryIsInvalidParameter() throws Exception {
        MvcResult result = mvc.perform(get("/api/v1/members").param("q", "q".repeat(101)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.errors[0].field").value("q"))
                .andExpect(jsonPath("$.errors[0].message").value("Uzunluq 100 simvoldan çox ola bilməz"))
                .andReturn();
        assertNoLeak(result);
        verify(memberService, never()).search(any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"a\0b", "tab\there"})
    void searchWithControlCharacterIsInvalidParameter(String q) throws Exception {
        mvc.perform(get("/api/v1/members").param("q", q))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.errors[0].field").value("q"));
        verify(memberService, never()).search(any(), any(), any());
    }

    @Test
    void searchWithNonBooleanActiveIsInvalidParameter() throws Exception {
        MvcResult result = mvc.perform(get("/api/v1/members").param("active", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.errors[0].field").value("active"))
                .andReturn();
        assertNoLeak(result);
        verify(memberService, never()).search(any(), any(), any());
    }
}
