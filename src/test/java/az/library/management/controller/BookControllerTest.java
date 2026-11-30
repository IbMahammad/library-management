package az.library.management.controller;

import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.model.response.BookResponse;
import az.library.management.model.request.BookCreateRequest;
import az.library.management.model.response.PageResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.MediaType;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.mockito.ArgumentMatchers.eq;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.any;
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

/** Web-slice test for BookController (validation, status codes, JSON); services are mocked. */
class BookControllerTest extends WebSliceTestBase {

    private static final BookResponse BOOK = new BookResponse(1L, "Əli və Nino",
            List.of(new BookResponse.BookAuthor(1L, "Qurban Səid"), new BookResponse.BookAuthor(2L, "Yusif Vəzir Çəmənzəminli")),
            "978-9952-34-123-4", 5, 5, false, Instant.parse("2026-11-16T08:30:00Z"));

    @Autowired
    private JsonMapper jsonMapper;

    @Test
    void createReturns201WithLocationAndPassesExactRequest() throws Exception {
        given(bookService.create(any())).willReturn(BOOK);

        mvc.perform(post("/api/books").contentType(MediaType.APPLICATION_JSON).content("""
                        {"title":"Əli və Nino","authorIds":[2,1,2],"isbn":"978-9952-34-123-4","totalCopies":5}"""))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "http://localhost/api/books/1"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.title").value("Əli və Nino"))
                .andExpect(jsonPath("$.availableCopies").value(5))
                .andExpect(jsonPath("$.authors[0].id").value(1))
                .andExpect(jsonPath("$.authors[0].fullName").value("Qurban Səid"))
                .andExpect(jsonPath("$.authors[1].id").value(2))
                .andExpect(jsonPath("$.author").doesNotExist())
                .andExpect(jsonPath("$.createdAt").value("2026-11-16T08:30:00Z"));

        ArgumentCaptor<BookCreateRequest> captor = ArgumentCaptor.forClass(BookCreateRequest.class);
        verify(bookService).create(captor.capture());
        // The duplicate id 2 collapsed into one: authorIds is a Set.
        assertThat(captor.getValue())
                .isEqualTo(new BookCreateRequest("Əli və Nino", Set.of(1L, 2L), "978-9952-34-123-4", 5));
    }

    @Test
    void createWithoutIsbnIsAccepted() throws Exception {
        given(bookService.create(any())).willReturn(BOOK);
        mvc.perform(post("/api/books").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"T\",\"authorIds\":[1],\"totalCopies\":10000}"))
                .andExpect(status().isCreated());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"title\":\"\",\"authorIds\":[1],\"totalCopies\":1}|title",
            "{\"title\":\"   \",\"authorIds\":[1],\"totalCopies\":1}|title",
            "{\"authorIds\":[1],\"totalCopies\":1}|title",
            "{\"title\":\"T\",\"authorIds\":[],\"totalCopies\":1}|authorIds",
            "{\"title\":\"T\",\"authorIds\":null,\"totalCopies\":1}|authorIds",
            "{\"title\":\"T\",\"totalCopies\":1}|authorIds",
            "{\"title\":\"T\",\"authorIds\":[1,2,3,4,5,6,7,8,9,10,11],\"totalCopies\":1}|authorIds",
            "{\"title\":\"T\",\"authorIds\":[1]}|totalCopies",
            "{\"title\":\"T\",\"authorIds\":[1],\"totalCopies\":0}|totalCopies",
            "{\"title\":\"T\",\"authorIds\":[1],\"totalCopies\":-1}|totalCopies",
            "{\"title\":\"T\",\"authorIds\":[1],\"totalCopies\":10001}|totalCopies",
            "{\"title\":\"T\",\"authorIds\":[1],\"isbn\":\"abc\",\"totalCopies\":1}|isbn",
            "{\"title\":\"T\",\"authorIds\":[1],\"isbn\":\"\",\"totalCopies\":1}|isbn",
            "{\"title\":\"T\",\"authorIds\":[1],\"isbn\":\"12345\",\"totalCopies\":1}|isbn",
            "{\"title\":\"T\",\"authorIds\":[1],\"isbn\":\"978-9952-34-123-4-5\",\"totalCopies\":1}|isbn",
            "{\"title\":\"T\",\"authorIds\":[1],\"isbn\":\"X78-9952-34-123\",\"totalCopies\":1}|isbn"
    })
    void createRejectsInvalidFields(String spec) throws Exception {
        String[] parts = spec.split("\\|");
        var result = mvc.perform(post("/api/books").contentType(MediaType.APPLICATION_JSON).content(parts[0]))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.type").value("urn:library:error:VALIDATION_FAILED"))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.instance").value("/api/books"))
                .andExpect(jsonPath("$.errors[*].field", hasItem(parts[1])))
                .andReturn();
        assertNoLeak(result);
        verify(bookService, never()).create(any());
    }

    @Test
    void oversizedTitleAndTooManyAuthorsAreRejectedWithLocalisedLimits() throws Exception {
        String longText = "a".repeat(256);
        mvc.perform(post("/api/books").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"" + longText + "\",\"authorIds\":[1,2,3,4,5,6,7,8,9,10,11],"
                                + "\"totalCopies\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors", hasSize(2)))
                .andExpect(jsonPath("$.errors[0].field").value("authorIds"))
                .andExpect(jsonPath("$.errors[0].message").value("Ən azı 1, ən çox 10 element olmalıdır"))
                .andExpect(jsonPath("$.errors[1].field").value("title"))
                .andExpect(jsonPath("$.errors[1].message").value("Uzunluq 255 simvoldan çox ola bilməz"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"[0]", "[-1]", "[1,0]", "[null]"})
    void nonPositiveOrNullAuthorIdIsRejected(String authorIds) throws Exception {
        var result = mvc.perform(post("/api/books").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"T\",\"authorIds\":" + authorIds + ",\"totalCopies\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].field", startsWith("authorIds")))
                .andReturn();
        assertNoLeak(result);
        verify(bookService, never()).create(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "\"1\"", "[\"1\"]", "[1.5]", "{\"id\":1}"})
    void authorIdsOfTheWrongTypeAreMalformedRequest(String authorIds) throws Exception {
        mvc.perform(post("/api/books").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"T\",\"authorIds\":" + authorIds + ",\"totalCopies\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
        verify(bookService, never()).create(any());
    }

    @Test
    void unknownAuthorIs404() throws Exception {
        given(bookService.create(any())).willThrow(new ApiException(ErrorCode.AUTHOR_NOT_FOUND));

        var result = mvc.perform(post("/api/books").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"T\",\"authorIds\":[999],\"totalCopies\":1}"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("AUTHOR_NOT_FOUND"))
                .andExpect(jsonPath("$.detail").value("Müəllif tapılmadı"))
                .andReturn();
        assertNoLeak(result);
    }

    @Test
    void maxLengthTitleIsAccepted() throws Exception {
        given(bookService.create(any())).willReturn(BOOK);
        mvc.perform(post("/api/books").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"" + "a".repeat(255) + "\",\"authorIds\":[1],\"totalCopies\":1}"))
                .andExpect(status().isCreated());
    }

    @Test
    void slicesUseTheApplicationJacksonConfigurationWithFailOnUnknownProperties() {
        // Guards against a vacuous unknown-property test: the slice must run Boot's Jackson 3 auto-configuration
        // with application.yaml applied.
        assertThat(jsonMapper.isEnabled(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"id", "availableCopies", "createdAt", "somethingElse"})
    void serverOwnedAndUnknownPropertiesAreRejected(String property) throws Exception {
        String value = property.equals("createdAt") ? "\"2026-01-01T00:00:00Z\"" : "3";
        var result = mvc.perform(post("/api/books").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"T\",\"authorIds\":[1],\"totalCopies\":5,\"" + property + "\":" + value + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"))
                .andExpect(jsonPath("$.errors[0].field").value(property))
                .andExpect(jsonPath("$.errors[0].message")
                        .value("Naməlum və ya server tərəfindən təyin olunan sahədir; sorğuda göndərilə bilməz"))
                .andReturn();
        assertNoLeak(result);
        verify(bookService, never()).create(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{", "{\"title\":\"T\",", "not json", "[]", "null", ""})
    void malformedOrMissingBodyIsMalformedRequest(String content) throws Exception {
        var result = mvc.perform(post("/api/books").contentType(MediaType.APPLICATION_JSON).content(content))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"))
                .andReturn();
        assertNoLeak(result);
    }

    @Test
    void wrongValueTypeIsMalformedRequestNamingTheField() throws Exception {
        var result = mvc.perform(post("/api/books").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"T\",\"authorIds\":[1],\"totalCopies\":\"abc\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"))
                .andExpect(jsonPath("$.errors[0].field").value("totalCopies"))
                .andExpect(jsonPath("$.errors[0].message").value("Dəyərin tipi və ya formatı yanlışdır"))
                .andReturn();
        assertNoLeak(result);
    }

    @Test
    void nonJsonContentTypeIs415() throws Exception {
        mvc.perform(post("/api/books").contentType(MediaType.TEXT_PLAIN).content("title=T"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
    }

    @Test
    void getReturnsBook() throws Exception {
        given(bookService.get(eq(1L), any())).willReturn(BOOK);
        mvc.perform(get("/api/books/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.isbn").value("978-9952-34-123-4"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "abc", "1.5", "99999999999999999999"})
    void invalidPathIdIsInvalidParameter(String id) throws Exception {
        var result = mvc.perform(get("/api/books/" + id))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.errors[0].field").value("id"))
                .andExpect(jsonPath("$.errors[0].message").value("Müsbət tam ədəd olmalıdır"))
                .andReturn();
        assertNoLeak(result);
        verify(bookService, never()).get(org.mockito.ArgumentMatchers.anyLong(), any());
    }

    @Test
    void listDefaultsToFirstPageOf20SortedByIdAscending() throws Exception {
        given(bookService.search(any(), any(), any(), any())).willReturn(new PageResponse<>(List.of(BOOK), 0, 20, 1, 1));

        mvc.perform(get("/api/books"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(1))
                .andExpect(jsonPath("$.totalElements").value(1));

        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
        verify(bookService).search(isNull(), isNull(), any(), captor.capture());
        assertThat(captor.getValue().getPageNumber()).isZero();
        assertThat(captor.getValue().getPageSize()).isEqualTo(20);
        assertThat(captor.getValue().getSort()).isEqualTo(Sort.by(Sort.Direction.ASC, "id"));
    }

    @Test
    void listIgnoresClientSortAndKeepsIdOrder() throws Exception {
        given(bookService.search(any(), any(), any(), any())).willReturn(new PageResponse<>(List.of(), 2, 100, 0, 0));
        mvc.perform(get("/api/books").param("page", "2").param("size", "100").param("sort", "title,desc"))
                .andExpect(status().isOk());
        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
        verify(bookService).search(isNull(), isNull(), any(), captor.capture());
        assertThat(captor.getValue().getPageNumber()).isEqualTo(2);
        assertThat(captor.getValue().getPageSize()).isEqualTo(100);
        assertThat(captor.getValue().getSort()).isEqualTo(Sort.by(Sort.Direction.ASC, "id"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"size=0", "size=101", "size=-5", "page=-1", "page=10000001", "page=100001", "size=abc", "page=x"})
    void invalidPagingIsInvalidParameter(String query) throws Exception {
        String[] kv = query.split("=");
        mvc.perform(get("/api/books").param(kv[0], kv[1]))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.errors[0].field").value(kv[0]))
                .andExpect(jsonPath("$.errors[0].message", not(containsString("{"))));
        verify(bookService, never()).search(any(), any(), any(), any());
    }
}
