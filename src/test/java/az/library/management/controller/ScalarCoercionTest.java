package az.library.management.controller;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Lead-engineer regression for review finding "lenient number parsing": Jackson 3 accepts 1.9 for an int and "5" for a
 * number by default, so {"bookId": 1.9} would borrow book 1. application.yaml disables both coercions.
 */
class ScalarCoercionTest extends WebSliceTestBase {

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"bookId\": 1.9, \"memberId\": 1}",
            "{\"bookId\": 1, \"memberId\": 2.0}",
            "{\"bookId\": \"1\", \"memberId\": 1}",
            "{\"bookId\": true, \"memberId\": 1}"})
    void borrowRejectsCoercedIds(String json) throws Exception {
        mvc.perform(post("/api/v1/loans").contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
        verify(loanService, never()).borrow(any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"title\": \"T\", \"author\": \"A\", \"totalCopies\": 1.5}",
            "{\"title\": \"T\", \"author\": \"A\", \"totalCopies\": \"5\"}"})
    void createBookRejectsCoercedCopies(String json) throws Exception {
        mvc.perform(post("/api/v1/books").contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
        verify(bookService, never()).create(any());
    }
}
