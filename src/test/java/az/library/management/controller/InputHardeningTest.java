package az.library.management.controller;

import az.library.management.model.response.BookResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Regressions for the silent-failure review: inputs that previously reached the database as 500s.
 *
 * <p>The values are JSON escape sequences ({@code BS + "u0000"}), built at runtime so the Java compiler's own
 * Unicode-escape pre-processing cannot turn them into raw characters (raw control characters are invalid JSON and are
 * already rejected by the parser as MALFORMED_REQUEST).
 */
class InputHardeningTest extends WebSliceTestBase {

    private static final String BS = "\\";

    private static String jsonEscapes(String template) {
        return template.replace("<BS>", BS);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Bad<BS>u0000Title", "Tab<BS>tTitle", "Lone<BS>ud800Surrogate", "Line<BS>nBreak",
            "Del<BS>u007fChar"})
    void titleWithControlCharactersOrLoneSurrogatesIsRejected(String template) throws Exception {
        String json = "{\"title\": \"" + jsonEscapes(template) + "\", \"authorIds\": [1], \"totalCopies\": 1}";
        mvc.perform(post("/api/books").contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].field").value("title"));
        verify(bookService, never()).create(any());
    }

    @Test
    void validSurrogatePairsAndAzerbaijaniLettersAreAccepted() throws Exception {
        when(bookService.create(any())).thenReturn(new BookResponse(1L, "t", List.of(), null, 1, 1, false, Instant.EPOCH));
        String json = "{\"title\": \"Əli və Nino " + jsonEscapes("<BS>ud83d<BS>udcda")
                + "\", \"authorIds\": [1], \"totalCopies\": 1}";
        mvc.perform(post("/api/books").contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isCreated());
    }

    @ParameterizedTest
    @ValueSource(strings = {"Nul<BS>u0000Name", "Lone<BS>udc00Name"})
    void memberNameWithInvalidCharactersIsRejected(String template) throws Exception {
        String json = "{\"fullName\": \"" + jsonEscapes(template) + "\", \"email\": \"a@b.az\"}";
        mvc.perform(post("/api/members").contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].field").value("fullName"));
        verify(memberService, never()).create(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"<BS>u0130nci@example.az", "aysel@ex<BS>u0259mple.az", "a b@example.az", "a@@b.az",
            "a@b"})
    void nonAsciiOrMalformedEmailIsRejected(String template) throws Exception {
        String json = "{\"fullName\": \"A\", \"email\": \"" + jsonEscapes(template) + "\"}";
        mvc.perform(post("/api/members").contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        verify(memberService, never()).create(any());
    }

    @Test
    void unhandledSpringClientErrorKeepsItsStatusInsteadOfBecoming500() throws Exception {
        when(bookService.get(anyLong(), any())).thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND));
        mvc.perform(get("/api/books/5"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
    }
}
