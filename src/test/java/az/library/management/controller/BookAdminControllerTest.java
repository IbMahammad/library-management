package az.library.management.controller;

import az.library.management.exceptions.ErrorCode;
import az.library.management.exceptions.ApiException;
import az.library.management.model.request.BookPatchRequest;
import az.library.management.model.request.BookUpdateRequest;
import az.library.management.model.response.BookResponse;
import az.library.management.model.response.PageResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.List;
import java.util.Set;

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
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Web-slice test for the book administration endpoints (edit, archive, delete, search); services are mocked. */
class BookAdminControllerTest extends WebSliceTestBase {

    private static final Instant CREATED = Instant.parse("2026-11-16T08:30:00Z");
    private static final List<BookResponse.BookAuthor> AUTHORS = List.of(new BookResponse.BookAuthor(1L, "Qurban Səid"));
    private static final BookResponse BOOK = new BookResponse(1L, "Əli və Nino", AUTHORS, "978-9952-34-123-4",
            5, 3, false, CREATED);
    private static final BookResponse ARCHIVED = new BookResponse(1L, "Əli və Nino", AUTHORS, null,
            5, 3, true, CREATED);

    // ------------------------------------------------------------------------------------------ PUT /books/{id}

    @Test
    void updateReturns200WithBookAndPassesExactRequest() throws Exception {
        given(bookService.update(eq(1L), any())).willReturn(BOOK);

        mvc.perform(put("/api/books/1").contentType(MediaType.APPLICATION_JSON).content("""
                        {"title":"Əli və Nino","authorIds":[1],"isbn":"978-9952-34-123-4"}"""))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().doesNotExist("Location"))
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.title").value("Əli və Nino"))
                .andExpect(jsonPath("$.isbn").value("978-9952-34-123-4"))
                .andExpect(jsonPath("$.totalCopies").value(5))
                .andExpect(jsonPath("$.availableCopies").value(3))
                .andExpect(jsonPath("$.archived").value(false))
                .andExpect(jsonPath("$.authors[0].fullName").value("Qurban Səid"));

        verify(bookService).update(1L, new BookUpdateRequest("Əli və Nino", Set.of(1L), "978-9952-34-123-4"));
    }

    @Test
    void updateWithoutOrWithNullIsbnPassesNullIsbn() throws Exception {
        given(bookService.update(eq(1L), any())).willReturn(BOOK);

        mvc.perform(put("/api/books/1").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"T\",\"authorIds\":[1]}"))
                .andExpect(status().isOk());
        mvc.perform(put("/api/books/1").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"T\",\"authorIds\":[1],\"isbn\":null}"))
                .andExpect(status().isOk());

        verify(bookService, org.mockito.Mockito.times(2)).update(1L, new BookUpdateRequest("T", Set.of(1L), null));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"title\":\"\",\"authorIds\":[1]}|title",
            "{\"title\":\"   \",\"authorIds\":[1]}|title",
            "{\"authorIds\":[1]}|title",
            "{\"title\":\"T\",\"authorIds\":[]}|authorIds",
            "{\"title\":\"T\"}|authorIds",
            "{\"title\":\"T\",\"authorIds\":[1,2,3,4,5,6,7,8,9,10,11]}|authorIds",
            "{\"title\":\"T\",\"authorIds\":[1],\"isbn\":\"abc\"}|isbn",
            "{\"title\":\"T\",\"authorIds\":[1],\"isbn\":\"\"}|isbn",
            "{\"title\":\"T\",\"authorIds\":[1],\"isbn\":\"978-9952-34-123-4-5\"}|isbn"
    })
    void updateRejectsInvalidFields(String spec) throws Exception {
        String[] parts = spec.split("\\|");
        MvcResult result = mvc.perform(put("/api/books/1").contentType(MediaType.APPLICATION_JSON).content(parts[0]))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.path").value("/api/books/1"))
                .andExpect(jsonPath("$.errors[*].field", hasItem(parts[1])))
                .andReturn();
        assertNoLeak(result);
        verify(bookService, never()).update(anyLong(), any());
    }

    @Test
    void updateWithOversizedTitleIsRejected() throws Exception {
        mvc.perform(put("/api/books/1").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"" + "a".repeat(256) + "\",\"authorIds\":[1]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].field").value("title"))
                .andExpect(jsonPath("$.errors[0].message").value("Uzunluq və ya element sayı 0 ilə 255 arasında olmalıdır"));
        verify(bookService, never()).update(anyLong(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"availableCopies", "totalCopies", "archived", "id", "createdAt", "somethingElse"})
    void updateRejectsServerOwnedAndUnknownProperties(String property) throws Exception {
        String value = switch (property) {
            case "archived" -> "true";
            case "createdAt" -> "\"2026-01-01T00:00:00Z\"";
            default -> "3";
        };
        MvcResult result = mvc.perform(put("/api/books/1").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"T\",\"authorIds\":[1],\"" + property + "\":" + value + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"))
                .andExpect(jsonPath("$.errors[0].field").value(property))
                .andExpect(jsonPath("$.errors[0].message")
                        .value("Naməlum və ya server tərəfindən təyin olunan sahədir; sorğuda göndərilə bilməz"))
                .andReturn();
        assertNoLeak(result);
        verify(bookService, never()).update(anyLong(), any());
    }

    @Test
    void updateOfUnknownBookIs404() throws Exception {
        given(bookService.update(eq(9L), any())).willThrow(new ApiException(ErrorCode.BOOK_NOT_FOUND));

        MvcResult result = mvc.perform(put("/api/books/9").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"T\",\"authorIds\":[1]}"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value("BOOK_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("Kitab tapılmadı"))
                .andReturn();
        assertNoLeak(result);
    }

    @Test
    void updateWithUnknownAuthorIs404() throws Exception {
        given(bookService.update(eq(1L), any())).willThrow(new ApiException(ErrorCode.AUTHOR_NOT_FOUND));

        MvcResult result = mvc.perform(put("/api/books/1").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"T\",\"authorIds\":[999]}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("AUTHOR_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("Müəllif tapılmadı"))
                .andReturn();
        assertNoLeak(result);
    }

    @Test
    void updateWithTakenIsbnIs409() throws Exception {
        given(bookService.update(eq(1L), any())).willThrow(new ApiException(ErrorCode.BOOK_ISBN_ALREADY_EXISTS));

        MvcResult result = mvc.perform(put("/api/books/1").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"T\",\"authorIds\":[1],\"isbn\":\"978-0-00-000000-2\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BOOK_ISBN_ALREADY_EXISTS"))
                .andExpect(jsonPath("$.message").value("Bu ISBN ilə kitab artıq mövcuddur"))
                .andReturn();
        assertNoLeak(result);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "abc"})
    void updateWithInvalidPathIdIsInvalidParameter(String id) throws Exception {
        mvc.perform(put("/api/books/" + id).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"T\",\"authorIds\":[1]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.errors[0].field").value("id"));
        verify(bookService, never()).update(anyLong(), any());
    }

    // ------------------------------------------------------------------------------------------ PATCH /books/{id}

    @Test
    void patchReturns200WithBookAndPassesOnlyTheSentField() throws Exception {
        given(bookService.patch(eq(1L), any())).willReturn(BOOK);

        mvc.perform(patch("/api/books/1").contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"Əli və Nino\"}"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().doesNotExist("Location"))
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.title").value("Əli və Nino"))
                .andExpect(jsonPath("$.totalCopies").value(5))
                .andExpect(jsonPath("$.availableCopies").value(3));

        verify(bookService).patch(1L, new BookPatchRequest("Əli və Nino", null, null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"title\":null,\"authorIds\":null,\"isbn\":null}"})
    void patchWithEmptyBodyOrOnlyNullsPassesNoChanges(String json) throws Exception {
        given(bookService.patch(eq(1L), any())).willReturn(BOOK);

        mvc.perform(patch("/api/books/1").contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(1));

        verify(bookService).patch(1L, new BookPatchRequest(null, null, null));
    }

    @Test
    void patchIgnoresDuplicateAuthorIdsLikePut() throws Exception {
        given(bookService.patch(eq(1L), any())).willReturn(BOOK);

        mvc.perform(patch("/api/books/1").contentType(MediaType.APPLICATION_JSON).content("{\"authorIds\":[1,1,2]}"))
                .andExpect(status().isOk());

        verify(bookService).patch(1L, new BookPatchRequest(null, Set.of(1L, 2L), null));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"title\":\"\"}|title",
            "{\"title\":\"   \"}|title",
            "{\"title\":\" 　\"}|title",
            "{\"authorIds\":[]}|authorIds",
            "{\"authorIds\":[1,2,3,4,5,6,7,8,9,10,11]}|authorIds",
            "{\"isbn\":\"abc\"}|isbn",
            "{\"isbn\":\"\"}|isbn",
            "{\"isbn\":\"978-9952-34-123-4-5\"}|isbn"
    })
    void patchRejectsInvalidFieldsThatAreSent(String spec) throws Exception {
        String[] parts = spec.split("\\|");
        MvcResult result = mvc.perform(patch("/api/books/1").contentType(MediaType.APPLICATION_JSON).content(parts[0]))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.path").value("/api/books/1"))
                .andExpect(jsonPath("$.errors[*].field", hasItem(parts[1])))
                .andReturn();
        assertNoLeak(result);
        verify(bookService, never()).patch(anyLong(), any());
    }

    @Test
    void patchWithBlankTitleHasTheSameMessageAsPut() throws Exception {
        mvc.perform(patch("/api/books/1").contentType(MediaType.APPLICATION_JSON).content("{\"title\":\" \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("title"))
                .andExpect(jsonPath("$.errors[0].message").value("Boş ola bilməz"));
        mvc.perform(put("/api/books/1").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\" \",\"authorIds\":[1]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("title"))
                .andExpect(jsonPath("$.errors[0].message").value("Boş ola bilməz"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"availableCopies", "totalCopies", "archived", "id", "createdAt", "somethingElse"})
    void patchRejectsServerOwnedAndUnknownProperties(String property) throws Exception {
        String value = property.equals("archived") ? "false" : "3";
        MvcResult result = mvc.perform(patch("/api/books/1").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"T\",\"" + property + "\":" + value + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"))
                .andExpect(jsonPath("$.errors[0].field").value(property))
                .andReturn();
        assertNoLeak(result);
        verify(bookService, never()).patch(anyLong(), any());
    }

    @Test
    void patchWithoutTokenIs401() throws Exception {
        mvc.perform(patch("/api/books/1").with(anonymous()).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        verify(bookService, never()).patch(anyLong(), any());
    }

    @Test
    void patchByAMemberIs403() throws Exception {
        mvc.perform(patch("/api/books/1").with(member(7)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"T\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        verify(bookService, never()).patch(anyLong(), any());
    }

    @Test
    void patchOfUnknownBookIs404() throws Exception {
        given(bookService.patch(eq(9L), any())).willThrow(new ApiException(ErrorCode.BOOK_NOT_FOUND));

        MvcResult result = mvc.perform(patch("/api/books/9").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("BOOK_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("Kitab tapılmadı"))
                .andReturn();
        assertNoLeak(result);
    }

    @Test
    void patchWithUnknownAuthorIs404AndTakenIsbnIs409() throws Exception {
        given(bookService.patch(eq(1L), any()))
                .willThrow(new ApiException(ErrorCode.AUTHOR_NOT_FOUND))
                .willThrow(new ApiException(ErrorCode.BOOK_ISBN_ALREADY_EXISTS));

        mvc.perform(patch("/api/books/1").contentType(MediaType.APPLICATION_JSON).content("{\"authorIds\":[999]}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("AUTHOR_NOT_FOUND"));
        mvc.perform(patch("/api/books/1").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"isbn\":\"978-0-00-000000-2\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BOOK_ISBN_ALREADY_EXISTS"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "abc"})
    void patchWithInvalidPathIdIsInvalidParameter(String id) throws Exception {
        mvc.perform(patch("/api/books/" + id).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.errors[0].field").value("id"));
        verify(bookService, never()).patch(anyLong(), any());
    }

    // ------------------------------------------------------------------------------------------ archive / reactivate

    @Test
    void archiveReturns200WithArchivedBook() throws Exception {
        given(bookService.archive(1L)).willReturn(ARCHIVED);

        mvc.perform(post("/api/books/1/archive"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.archived").value(true))
                .andExpect(jsonPath("$.isbn").hasJsonPath());
        verify(bookService).archive(1L);
    }

    @Test
    void reactivateReturns200WithActiveBook() throws Exception {
        given(bookService.reactivate(1L)).willReturn(BOOK);

        mvc.perform(post("/api/books/1/reactivate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.archived").value(false));
        verify(bookService).reactivate(1L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"archive", "reactivate"})
    void archiveAndReactivateOfUnknownBookAre404(String action) throws Exception {
        given(bookService.archive(9L)).willThrow(new ApiException(ErrorCode.BOOK_NOT_FOUND));
        given(bookService.reactivate(9L)).willThrow(new ApiException(ErrorCode.BOOK_NOT_FOUND));

        MvcResult result = mvc.perform(post("/api/books/9/" + action))
                .andExpect(status().isNotFound())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value("BOOK_NOT_FOUND"))
                .andExpect(jsonPath("$.path").value("/api/books/9/" + action))
                .andReturn();
        assertNoLeak(result);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0/archive", "-1/archive", "x/archive", "0/reactivate", "abc/reactivate"})
    void archiveAndReactivateWithInvalidIdAreInvalidParameter(String path) throws Exception {
        mvc.perform(post("/api/books/" + path))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.errors[0].field").value("id"));
        verify(bookService, never()).archive(anyLong());
        verify(bookService, never()).reactivate(anyLong());
    }

    // ------------------------------------------------------------------------------------------ DELETE /books/{id}

    @Test
    void deleteReturns204WithEmptyBody() throws Exception {
        mvc.perform(delete("/api/books/1"))
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));
        verify(bookService).delete(1L);
    }

    @Test
    void deleteOfBookWithHistoryIs409() throws Exception {
        willThrow(new ApiException(ErrorCode.BOOK_HAS_HISTORY)).given(bookService).delete(1L);

        MvcResult result = mvc.perform(delete("/api/books/1"))
                .andExpect(status().isConflict())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value("BOOK_HAS_HISTORY"))
                .andExpect(jsonPath("$.message")
                        .value("Kitabın götürmə və ya stok tarixçəsi var, ona görə silinə bilməz. Kitabı arxivləyin"))
                .andReturn();
        assertNoLeak(result);
    }

    @Test
    void deleteOfBookWithHistoryIsLocalisedInEnglish() throws Exception {
        willThrow(new ApiException(ErrorCode.BOOK_HAS_HISTORY)).given(bookService).delete(1L);

        mvc.perform(delete("/api/books/1").header("Accept-Language", "en"))
                .andExpect(status().isConflict())
                .andExpect(header().string("Content-Language", "en"))
                .andExpect(jsonPath("$.message")
                        .value("The book has loan or stock history and cannot be deleted. Archive it instead"));
    }

    @Test
    void deleteOfUnknownBookIs404() throws Exception {
        willThrow(new ApiException(ErrorCode.BOOK_NOT_FOUND)).given(bookService).delete(9L);

        mvc.perform(delete("/api/books/9"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("BOOK_NOT_FOUND"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "abc"})
    void deleteWithInvalidIdIsInvalidParameter(String id) throws Exception {
        mvc.perform(delete("/api/books/" + id))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.errors[0].field").value("id"));
        verify(bookService, never()).delete(anyLong());
    }

    // ------------------------------------------------------------------------------------------ GET /books?q=&archived=

    @Test
    void searchPassesQueryArchivedFilterAndIdAscendingPaging() throws Exception {
        given(bookService.search(any(), any(), any(), any())).willReturn(new PageResponse<>(List.of(ARCHIVED), 1, 5, 6, 2));

        mvc.perform(get("/api/books").param("q", "Nino 50%").param("archived", "true")
                        .param("page", "1").param("size", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].archived").value(true))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(5))
                .andExpect(jsonPath("$.totalElements").value(6))
                .andExpect(jsonPath("$.totalPages").value(2));

        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
        verify(bookService).search(eq("Nino 50%"), eq(Boolean.TRUE), any(), captor.capture());
        assertThat(captor.getValue().getPageNumber()).isEqualTo(1);
        assertThat(captor.getValue().getPageSize()).isEqualTo(5);
    }

    @Test
    void searchPassesArchivedFalseAndNoQuery() throws Exception {
        given(bookService.search(any(), any(), any(), any())).willReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        mvc.perform(get("/api/books").param("archived", "false"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty());

        verify(bookService).search(isNull(), eq(Boolean.FALSE), any(), any());
    }

    @Test
    void searchAcceptsAQueryOfExactly100Characters() throws Exception {
        given(bookService.search(any(), any(), any(), any())).willReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));
        String q = "q".repeat(100);

        mvc.perform(get("/api/books").param("q", q)).andExpect(status().isOk());

        verify(bookService).search(eq(q), isNull(), any(), any());
    }

    @Test
    void searchWithTooLongQueryIsInvalidParameter() throws Exception {
        MvcResult result = mvc.perform(get("/api/books").param("q", "q".repeat(101)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.errors[0].field").value("q"))
                .andExpect(jsonPath("$.errors[0].message").value("Uzunluq və ya element sayı 0 ilə 100 arasında olmalıdır"))
                .andReturn();
        assertNoLeak(result);
        verify(bookService, never()).search(any(), any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "truee", "2"})
    void searchWithNonBooleanArchivedIsInvalidParameter(String value) throws Exception {
        MvcResult result = mvc.perform(get("/api/books").param("archived", value))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.errors[0].field").value("archived"))
                .andExpect(jsonPath("$.errors[0].message").value("Dəyərin tipi və ya formatı yanlışdır"))
                .andReturn();
        assertNoLeak(result);
        verify(bookService, never()).search(any(), any(), any(), any());
    }
}
