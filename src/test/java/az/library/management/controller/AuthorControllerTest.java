package az.library.management.controller;

import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.model.request.AuthorCreateRequest;
import az.library.management.model.request.AuthorUpdateRequest;
import az.library.management.model.response.AuthorResponse;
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

/** Web-slice test for AuthorController (validation, status codes, JSON); services are mocked. */
class AuthorControllerTest extends WebSliceTestBase {

    private static final AuthorResponse AUTHOR = new AuthorResponse(3L, "İlyas Əfəndiyev",
            Instant.parse("2026-11-16T08:30:00Z"));

    // ------------------------------------------------------------------------------------------ POST /authors

    @Test
    void createReturns201WithLocationAndPassesExactRequest() throws Exception {
        given(authorService.create(any())).willReturn(AUTHOR);

        mvc.perform(post("/api/authors").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"İlyas Əfəndiyev\"}"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "http://localhost/api/authors/3"))
                .andExpect(jsonPath("$.id").value(3))
                .andExpect(jsonPath("$.fullName").value("İlyas Əfəndiyev"))
                .andExpect(jsonPath("$.createdAt").value("2026-11-16T08:30:00Z"));

        verify(authorService).create(new AuthorCreateRequest("İlyas Əfəndiyev"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"fullName\":\"\"}", "{\"fullName\":\"   \"}", "{}", "{\"fullName\":null}"})
    void createRejectsMissingOrBlankName(String content) throws Exception {
        MvcResult result = mvc.perform(post("/api/authors").contentType(MediaType.APPLICATION_JSON).content(content))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[*].field", hasItem("fullName")))
                .andReturn();
        assertNoLeak(result);
        verify(authorService, never()).create(any());
    }

    @Test
    void createRejectsOversizedName() throws Exception {
        mvc.perform(post("/api/authors").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"" + "a".repeat(256) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("fullName"))
                .andExpect(jsonPath("$.errors[0].message").value("Uzunluq 255 simvoldan çox ola bilməz"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"id", "createdAt", "books"})
    void createRejectsServerOwnedAndUnknownProperties(String property) throws Exception {
        mvc.perform(post("/api/authors").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"X\",\"" + property + "\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"))
                .andExpect(jsonPath("$.errors[0].field").value(property));
        verify(authorService, never()).create(any());
    }

    @Test
    void duplicateNameIs409() throws Exception {
        given(authorService.create(any())).willThrow(new ApiException(ErrorCode.AUTHOR_ALREADY_EXISTS));

        MvcResult result = mvc.perform(post("/api/authors").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"ilyas əfəndiyev\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AUTHOR_ALREADY_EXISTS"))
                .andExpect(jsonPath("$.detail").value("Bu adla müəllif artıq mövcuddur"))
                .andReturn();
        assertNoLeak(result);
        mvc.perform(post("/api/authors").header("Accept-Language", "en").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"ilyas əfəndiyev\"}"))
                .andExpect(jsonPath("$.detail").value("An author with this name already exists"));
    }

    // ------------------------------------------------------------------------------------------ GET

    @Test
    void getReturnsAuthor() throws Exception {
        given(authorService.get(3L)).willReturn(AUTHOR);

        mvc.perform(get("/api/authors/3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value("İlyas Əfəndiyev"));
    }

    @Test
    void unknownAuthorIs404() throws Exception {
        given(authorService.get(9L)).willThrow(new ApiException(ErrorCode.AUTHOR_NOT_FOUND));

        mvc.perform(get("/api/authors/9"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("AUTHOR_NOT_FOUND"))
                .andExpect(jsonPath("$.detail").value("Müəllif tapılmadı"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "abc"})
    void invalidPathIdIsInvalidParameter(String id) throws Exception {
        mvc.perform(get("/api/authors/" + id))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.errors[0].field").value("id"));
        verify(authorService, never()).get(anyLong());
    }

    @Test
    void listPassesQueryAndPagingSortedById() throws Exception {
        given(authorService.search(any(), any())).willReturn(new PageResponse<>(List.of(AUTHOR), 1, 5, 6, 2));

        mvc.perform(get("/api/authors").param("q", "ilyas").param("page", "1").param("size", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(3))
                .andExpect(jsonPath("$.totalElements").value(6));

        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
        verify(authorService).search(eq("ilyas"), captor.capture());
        assertThat(captor.getValue().getPageNumber()).isEqualTo(1);
        assertThat(captor.getValue().getPageSize()).isEqualTo(5);
        assertThat(captor.getValue().getSort()).isEqualTo(Sort.by(Sort.Direction.ASC, "id"));
    }

    @Test
    void listWithoutQueryPassesNull() throws Exception {
        given(authorService.search(any(), any())).willReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        mvc.perform(get("/api/authors")).andExpect(status().isOk());

        verify(authorService).search(isNull(), any());
    }

    @Test
    void oversizedQueryIsInvalidParameter() throws Exception {
        mvc.perform(get("/api/authors").param("q", "q".repeat(101)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.errors[0].field").value("q"));
        verify(authorService, never()).search(any(), any());
    }

    // ------------------------------------------------------------------------------------------ PUT /authors/{id}

    @Test
    void renameReturns200AndPassesExactRequest() throws Exception {
        given(authorService.update(eq(3L), any())).willReturn(AUTHOR);

        mvc.perform(put("/api/authors/3").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"İlyas Əfəndiyev\"}"))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("Location"))
                .andExpect(jsonPath("$.id").value(3));

        verify(authorService).update(3L, new AuthorUpdateRequest("İlyas Əfəndiyev"));
    }

    @Test
    void renameWithBlankNameIsRejected() throws Exception {
        mvc.perform(put("/api/authors/3").contentType(MediaType.APPLICATION_JSON).content("{\"fullName\":\" \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        verify(authorService, never()).update(anyLong(), any());
    }

    // ------------------------------------------------------------------------------------------ DELETE /authors/{id}

    @Test
    void deleteReturns204WithoutBody() throws Exception {
        mvc.perform(delete("/api/authors/3"))
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));
        verify(authorService).delete(3L);
    }

    @Test
    void deleteOfAuthorWithBooksIs409InBothLanguages() throws Exception {
        willThrow(new ApiException(ErrorCode.AUTHOR_HAS_BOOKS)).given(authorService).delete(3L);

        MvcResult result = mvc.perform(delete("/api/authors/3"))
                .andExpect(status().isConflict())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("AUTHOR_HAS_BOOKS"))
                .andExpect(jsonPath("$.detail").value(
                        "Müəllifin kitabları var, ona görə silinə bilməz. Əvvəlcə kitablardan müəllifi çıxarın"))
                .andReturn();
        assertNoLeak(result);
        mvc.perform(delete("/api/authors/3").header("Accept-Language", "en"))
                .andExpect(jsonPath("$.detail").value(
                        "The author has books and cannot be deleted. Remove the author from those books first"));
    }
}
