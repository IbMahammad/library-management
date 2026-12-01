package az.library.management.controller;

import az.library.management.exceptions.ErrorCode;
import az.library.management.exceptions.ApiException;
import az.library.management.model.request.LoanCreateRequest;
import az.library.management.model.response.LoanResponse;
import az.library.management.model.response.PageResponse;
import az.library.management.model.enums.LoanStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Web-slice test for LoanController (borrow/return validation, status codes, JSON); services are mocked. */
class LoanControllerTest extends WebSliceTestBase {

    private static final LoanResponse ACTIVE = new LoanResponse(10L, 1L, 2L, LoanStatus.ACTIVE,
            LocalDate.of(2026, 11, 16), LocalDate.of(2026, 11, 30), null, false);
    private static final LoanResponse RETURNED = new LoanResponse(10L, 1L, 2L, LoanStatus.RETURNED,
            LocalDate.of(2026, 11, 16), LocalDate.of(2026, 11, 30), LocalDate.of(2026, 11, 20), false);

    @Test
    void borrowReturns201WithLocation() throws Exception {
        given(loanService.borrow(eq(new LoanCreateRequest(1L, 2L)), any())).willReturn(ACTIVE);

        mvc.perform(post("/api/loans").contentType(MediaType.APPLICATION_JSON).content("{\"bookId\":1,\"memberId\":2}"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "http://localhost/api/loans/10"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.borrowDate").value("2026-11-16"))
                // Present and null (stable shape), not omitted.
                .andExpect(jsonPath("$.returnDate").hasJsonPath())
                .andExpect(jsonPath("$.returnDate").value(org.hamcrest.Matchers.nullValue()));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"memberId\":2}|bookId",
            "{\"bookId\":1}|memberId",
            "{}|bookId",
            "{\"bookId\":0,\"memberId\":2}|bookId",
            "{\"bookId\":-1,\"memberId\":2}|bookId",
            "{\"bookId\":1,\"memberId\":0}|memberId",
            "{\"bookId\":null,\"memberId\":2}|bookId"
    })
    void borrowRejectsMissingOrNonPositiveIds(String spec) throws Exception {
        String[] parts = spec.split("\\|");
        var result = mvc.perform(post("/api/loans").contentType(MediaType.APPLICATION_JSON).content(parts[0]))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[*].field", hasItem(parts[1])))
                .andReturn();
        assertNoLeak(result);
        verify(loanService, never()).borrow(any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"id\":5", "\"status\":\"RETURNED\"", "\"borrowDate\":\"2020-01-01\"",
            "\"returnDate\":\"2020-01-01\"", "\"createdAt\":\"2020-01-01T00:00:00Z\""})
    void borrowRejectsServerOwnedFields(String extra) throws Exception {
        mvc.perform(post("/api/loans").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookId\":1,\"memberId\":2," + extra + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
        verify(loanService, never()).borrow(any(), any());
    }

    @Test
    void returnTakesNoBodyAndReturns200() throws Exception {
        given(loanService.returnLoan(eq(10L), any())).willReturn(RETURNED);
        mvc.perform(post("/api/loans/10/return"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RETURNED"))
                .andExpect(jsonPath("$.returnDate").value("2026-11-20"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-10", "ten"})
    void returnWithInvalidIdIsInvalidParameter(String id) throws Exception {
        mvc.perform(post("/api/loans/" + id + "/return"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.errors[0].field").value("id"));
        verify(loanService, never()).returnLoan(anyLong(), any());
    }

    @Test
    void getLoan() throws Exception {
        given(loanService.get(eq(10L), any())).willReturn(ACTIVE);
        mvc.perform(get("/api/loans/10")).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(10));
    }

    @Test
    void memberGetsTheNotFoundBodyForALoanTheyMayNotSee() throws Exception {
        given(loanService.get(eq(10L), any())).willThrow(new ApiException(ErrorCode.LOAN_NOT_FOUND));
        given(loanService.returnLoan(eq(10L), any())).willThrow(new ApiException(ErrorCode.LOAN_NOT_FOUND));

        mvc.perform(get("/api/loans/10").with(member(7)))
                .andExpect(status().isNotFound())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.code").value("LOAN_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("Kitab götürmə qeydi tapılmadı"));
        mvc.perform(post("/api/loans/10/return").with(member(7)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("LOAN_NOT_FOUND"));
    }

    @Test
    void listPassesFiltersAndPaging() throws Exception {
        given(loanService.list(eq(2L), eq(LoanStatus.ACTIVE), org.mockito.ArgumentMatchers.anyBoolean(), any(), any())).willReturn(new PageResponse<>(List.of(ACTIVE), 1, 5, 6, 2));

        mvc.perform(get("/api/loans").param("memberId", "2").param("status", "ACTIVE")
                        .param("page", "1").param("size", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].status").value("ACTIVE"))
                .andExpect(jsonPath("$.page").value(1));

        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
        verify(loanService).list(eq(2L), eq(LoanStatus.ACTIVE), org.mockito.ArgumentMatchers.anyBoolean(), any(), captor.capture());
        assertThat(captor.getValue().getPageNumber()).isEqualTo(1);
        assertThat(captor.getValue().getPageSize()).isEqualTo(5);
    }

    @Test
    void listWithoutFiltersPassesNulls() throws Exception {
        given(loanService.list(isNull(), isNull(), org.mockito.ArgumentMatchers.anyBoolean(), any(), any())).willReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));
        mvc.perform(get("/api/loans")).andExpect(status().isOk()).andExpect(jsonPath("$.content").isEmpty());
        verify(loanService).list(isNull(), isNull(), org.mockito.ArgumentMatchers.anyBoolean(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"FOO", "active", ""})
    void unknownStatusIsInvalidParameterListingAllowedValues(String value) throws Exception {
        if (value.isEmpty()) {
            // An empty status means "no filter" (Spring converts "" to null for an optional enum).
            given(loanService.list(isNull(), isNull(), org.mockito.ArgumentMatchers.anyBoolean(), any(), any())).willReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));
            mvc.perform(get("/api/loans").param("status", value)).andExpect(status().isOk());
            return;
        }
        mvc.perform(get("/api/loans").param("status", value))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.errors[0].field").value("status"))
                .andExpect(jsonPath("$.errors[0].message").value("İcazə verilən dəyərlər: ACTIVE, RETURNED"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "abc"})
    void invalidMemberIdFilterIsInvalidParameter(String value) throws Exception {
        mvc.perform(get("/api/loans").param("memberId", value))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.errors[0].field").value("memberId"))
                .andExpect(jsonPath("$.errors[0].message").value("Müsbət tam ədəd olmalıdır"));
        verify(loanService, never()).list(any(), any(), org.mockito.ArgumentMatchers.anyBoolean(), any(), any());
    }

    @Test
    void borrowOfArchivedBookIs409InAzerbaijaniByDefault() throws Exception {
        given(loanService.borrow(any(), any())).willThrow(new ApiException(ErrorCode.BOOK_ARCHIVED));

        var result = mvc.perform(post("/api/loans").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookId\":1,\"memberId\":2}"))
                .andExpect(status().isConflict())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(header().string("Content-Language", "az"))
                .andExpect(header().doesNotExist("Location"))
                .andExpect(jsonPath("$.code").value("BOOK_ARCHIVED"))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.message").value("Kitab arxivdədir və götürülə bilməz"))
                .andExpect(jsonPath("$.path").value("/api/loans"))
                .andReturn();
        assertNoLeak(result);
    }

    @Test
    void borrowOfArchivedBookIsLocalisedInEnglish() throws Exception {
        given(loanService.borrow(any(), any())).willThrow(new ApiException(ErrorCode.BOOK_ARCHIVED));

        mvc.perform(post("/api/loans").header("Accept-Language", "en").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookId\":1,\"memberId\":2}"))
                .andExpect(status().isConflict())
                .andExpect(header().string("Content-Language", "en"))
                .andExpect(jsonPath("$.code").value("BOOK_ARCHIVED"))
                .andExpect(jsonPath("$.message").value("The book is archived and cannot be borrowed"));
    }

    @Test
    void borrowByInactiveMemberIs409InBothLanguages() throws Exception {
        given(loanService.borrow(any(), any())).willThrow(new ApiException(ErrorCode.MEMBER_INACTIVE));

        var result = mvc.perform(post("/api/loans").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookId\":1,\"memberId\":2}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MEMBER_INACTIVE"))
                .andExpect(jsonPath("$.message").value("Üzv deaktiv edilib və kitab götürə bilməz"))
                .andReturn();
        assertNoLeak(result);

        mvc.perform(post("/api/loans").header("Accept-Language", "en").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookId\":1,\"memberId\":2}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("The member is inactive and cannot borrow books"));
    }
}
