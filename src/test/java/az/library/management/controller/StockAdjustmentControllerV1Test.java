package az.library.management.controller;

import az.library.management.exceptions.BookNotFoundException;
import az.library.management.exceptions.NotEnoughAvailableCopiesException;
import az.library.management.exceptions.TotalCopiesLimitExceededException;
import az.library.management.model.enums.StockAdjustmentType;
import az.library.management.model.request.StockAdjustmentRequestV1;
import az.library.management.model.response.PageResponse;
import az.library.management.model.response.StockAdjustmentResponseV1;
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
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Kitabın stok dəyişiklikləri (POST/GET /api/v1/books/{id}/stock-adjustments) üçün web-slice testi.
 */
class StockAdjustmentControllerV1Test extends WebSliceTestBase {

    private static final String URL = "/api/v1/books/1/stock-adjustments";
    private static final String BS = "\\";
    private static final StockAdjustmentResponseV1 WITHDRAWN = new StockAdjustmentResponseV1(7L, 1L,
            StockAdjustmentType.WITHDRAW, 2, "Cildi zədələnib", 3, 1, Instant.parse("2026-11-22T08:30:00Z"));

    private static String body(String type, Object copies, String reason) {
        return "{\"type\":\"" + type + "\",\"copies\":" + copies + ",\"reason\":\"" + reason + "\"}";
    }

    // ------------------------------------------------------------------------------------------ POST

    @Test
    void adjustReturns201WithAdjustmentAndNoLocation() throws Exception {
        given(stockService.adjust(eq(1L), any())).willReturn(WITHDRAWN);

        mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(body("WITHDRAW", 2, "Cildi zədələnib")))
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist("Location"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.id").value(7))
                .andExpect(jsonPath("$.bookId").value(1))
                .andExpect(jsonPath("$.type").value("WITHDRAW"))
                .andExpect(jsonPath("$.copies").value(2))
                .andExpect(jsonPath("$.reason").value("Cildi zədələnib"))
                .andExpect(jsonPath("$.totalCopiesAfter").value(3))
                .andExpect(jsonPath("$.availableCopiesAfter").value(1))
                .andExpect(jsonPath("$.createdAt").value("2026-11-22T08:30:00Z"));

        verify(stockService).adjust(1L, new StockAdjustmentRequestV1(StockAdjustmentType.WITHDRAW, 2, "Cildi zədələnib"));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 10_000})
    void adjustAcceptsTheCopyBounds(int copies) throws Exception {
        given(stockService.adjust(eq(1L), any())).willReturn(WITHDRAWN);

        mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(body("ADD", copies, "Yeni nüsxələr")))
                .andExpect(status().isCreated());

        verify(stockService).adjust(1L, new StockAdjustmentRequestV1(StockAdjustmentType.ADD, copies, "Yeni nüsxələr"));
    }

    @Test
    void adjustAcceptsAReasonOf500Characters() throws Exception {
        given(stockService.adjust(eq(1L), any())).willReturn(WITHDRAWN);
        mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(body("ADD", 1, "r".repeat(500))))
                .andExpect(status().isCreated());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"type\":\"ADD\",\"copies\":0,\"reason\":\"r\"}|copies",
            "{\"type\":\"ADD\",\"copies\":-1,\"reason\":\"r\"}|copies",
            "{\"type\":\"ADD\",\"copies\":10001,\"reason\":\"r\"}|copies",
            "{\"type\":\"ADD\",\"reason\":\"r\"}|copies",
            "{\"type\":\"ADD\",\"copies\":null,\"reason\":\"r\"}|copies",
            "{\"copies\":1,\"reason\":\"r\"}|type",
            "{\"type\":\"ADD\",\"copies\":1}|reason",
            "{\"type\":\"ADD\",\"copies\":1,\"reason\":\"\"}|reason",
            "{\"type\":\"ADD\",\"copies\":1,\"reason\":\"   \"}|reason"
    })
    void adjustRejectsInvalidFields(String spec) throws Exception {
        String[] parts = spec.split("\\|");
        MvcResult result = mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(parts[0]))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.instance").value(URL))
                .andExpect(jsonPath("$.errors[*].field", hasItem(parts[1])))
                .andReturn();
        assertNoLeak(result);
        verify(stockService, never()).adjust(anyLong(), any());
    }

    @Test
    void adjustWithTooManyCopiesNamesTheLimit() throws Exception {
        mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(body("ADD", 10_001, "r")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("copies"))
                .andExpect(jsonPath("$.errors[0].message").value("Ən çox 10000 ola bilər"));
    }

    @Test
    void adjustWithTooLongReasonIsRejected() throws Exception {
        mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(body("ADD", 1, "r".repeat(501))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].field").value("reason"))
                .andExpect(jsonPath("$.errors[0].message").value("Uzunluq 500 simvoldan çox ola bilməz"));
        verify(stockService, never()).adjust(anyLong(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"u0000", "u0007", "t", "n", "ud800"})
    void adjustWithControlCharacterOrLoneSurrogateInReasonIsRejected(String escape) throws Exception {
        // A JSON escape sequence, so the parser accepts it and the SAFE_TEXT rule has to reject it.
        String reason = "Bad" + BS + escape + "Reason";
        MvcResult result = mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(body("WITHDRAW", 1, reason)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].field").value("reason"))
                .andExpect(jsonPath("$.errors[0].message")
                        .value("İcazə verilməyən simvollar var (idarəetmə simvolları və ya yanlış Unicode)"))
                .andReturn();
        assertNoLeak(result);
        verify(stockService, never()).adjust(anyLong(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"REMOVE", "add", ""})
    void adjustWithUnknownTypeIsMalformedRequestNamingTheField(String type) throws Exception {
        MvcResult result = mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(body(type, 1, "r")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"))
                .andExpect(jsonPath("$.errors[0].field").value("type"))
                .andReturn();
        assertNoLeak(result);
        verify(stockService, never()).adjust(anyLong(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"bookId\":2", "\"totalCopiesAfter\":3", "\"id\":1", "\"createdAt\":\"2026-01-01T00:00:00Z\""})
    void adjustRejectsServerOwnedProperties(String extra) throws Exception {
        mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"ADD\",\"copies\":1,\"reason\":\"r\"," + extra + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"))
                .andExpect(jsonPath("$.errors[0].field").value(extra.substring(1, extra.indexOf('"', 1))));
        verify(stockService, never()).adjust(anyLong(), any());
    }

    @Test
    void adjustWithNonIntegerCopiesIsMalformedRequest() throws Exception {
        mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(body("ADD", "\"many\"", "r")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"))
                .andExpect(jsonPath("$.errors[0].field").value("copies"));
        verify(stockService, never()).adjust(anyLong(), any());
    }

    @Test
    void withdrawingMoreThanAvailableIs409InAzerbaijaniByDefault() throws Exception {
        given(stockService.adjust(eq(1L), any())).willThrow(new NotEnoughAvailableCopiesException(1L));

        MvcResult result = mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(body("WITHDRAW", 9, "r")))
                .andExpect(status().isConflict())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string("Content-Language", "az"))
                .andExpect(jsonPath("$.code").value("NOT_ENOUGH_AVAILABLE_COPIES"))
                .andExpect(jsonPath("$.type").value("urn:library:error:NOT_ENOUGH_AVAILABLE_COPIES"))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.detail").value("Rəfdə bu qədər əlçatan nüsxə yoxdur"))
                .andExpect(jsonPath("$.instance").value(URL))
                .andReturn();
        assertNoLeak(result);
    }

    @Test
    void withdrawingMoreThanAvailableIsLocalisedInEnglish() throws Exception {
        given(stockService.adjust(eq(1L), any())).willThrow(new NotEnoughAvailableCopiesException(1L));

        mvc.perform(post(URL).header("Accept-Language", "en-US").contentType(MediaType.APPLICATION_JSON)
                        .content(body("WITHDRAW", 9, "r")))
                .andExpect(status().isConflict())
                .andExpect(header().string("Content-Language", "en"))
                .andExpect(jsonPath("$.code").value("NOT_ENOUGH_AVAILABLE_COPIES"))
                .andExpect(jsonPath("$.detail").value("There are not enough available copies on the shelf"));
    }

    @Test
    void addingBeyondTheTotalLimitIs409() throws Exception {
        given(stockService.adjust(eq(1L), any())).willThrow(new TotalCopiesLimitExceededException(1L));

        MvcResult result = mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(body("ADD", 10_000, "r")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TOTAL_COPIES_LIMIT_EXCEEDED"))
                .andExpect(jsonPath("$.detail").value("Kitabın ümumi nüsxə sayı 10000-dən çox ola bilməz"))
                .andReturn();
        assertNoLeak(result);
    }

    @Test
    void adjustingUnknownBookIs404() throws Exception {
        given(stockService.adjust(eq(1L), any())).willThrow(new BookNotFoundException(1L));

        mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(body("ADD", 1, "r")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("BOOK_NOT_FOUND"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "abc"})
    void adjustWithInvalidBookIdIsInvalidParameter(String id) throws Exception {
        mvc.perform(post("/api/v1/books/" + id + "/stock-adjustments").contentType(MediaType.APPLICATION_JSON)
                        .content(body("ADD", 1, "r")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.errors[0].field").value("id"));
        verify(stockService, never()).adjust(anyLong(), any());
    }

    // ------------------------------------------------------------------------------------------ GET

    @Test
    void historyIsPagedByIdAscending() throws Exception {
        given(stockService.listForBook(eq(1L), any())).willReturn(new PageResponse<>(List.of(WITHDRAWN), 2, 10, 21, 3));

        mvc.perform(get(URL).param("page", "2").param("size", "10").param("sort", "createdAt,desc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(7))
                .andExpect(jsonPath("$.content[0].type").value("WITHDRAW"))
                .andExpect(jsonPath("$.page").value(2))
                .andExpect(jsonPath("$.totalElements").value(21));

        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
        verify(stockService).listForBook(eq(1L), captor.capture());
        assertThat(captor.getValue().getPageNumber()).isEqualTo(2);
        assertThat(captor.getValue().getPageSize()).isEqualTo(10);
        assertThat(captor.getValue().getSort()).isEqualTo(Sort.by(Sort.Direction.ASC, "id"));
    }

    @Test
    void historyDefaultsToFirstPageOf20() throws Exception {
        given(stockService.listForBook(eq(1L), any())).willReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        mvc.perform(get(URL)).andExpect(status().isOk()).andExpect(jsonPath("$.content").isEmpty());

        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
        verify(stockService).listForBook(eq(1L), captor.capture());
        assertThat(captor.getValue().getPageNumber()).isZero();
        assertThat(captor.getValue().getPageSize()).isEqualTo(20);
    }

    @Test
    void historyOfUnknownBookIs404() throws Exception {
        given(stockService.listForBook(eq(1L), any())).willThrow(new BookNotFoundException(1L));

        MvcResult result = mvc.perform(get(URL))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("BOOK_NOT_FOUND"))
                .andReturn();
        assertNoLeak(result);
    }

    @ParameterizedTest
    @ValueSource(strings = {"size=0", "size=101", "page=-1", "page=100001"})
    void historyWithInvalidPagingIsInvalidParameter(String query) throws Exception {
        String[] kv = query.split("=");
        mvc.perform(get(URL).param(kv[0], kv[1]))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.errors[0].field").value(kv[0]));
        verify(stockService, never()).listForBook(anyLong(), any());
    }

    @Test
    void historyWithInvalidBookIdIsInvalidParameter() throws Exception {
        mvc.perform(get("/api/v1/books/0/stock-adjustments"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.errors[0].field").value("id"));
        verify(stockService, never()).listForBook(anyLong(), any());
    }
}
