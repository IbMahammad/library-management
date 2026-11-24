package az.library.management.controller;

import az.library.management.model.request.MemberCreateRequestV1;
import az.library.management.model.response.MemberResponseV1;
import az.library.management.model.response.PageResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;

import java.time.Instant;
import java.util.List;

import static org.hamcrest.Matchers.hasItem;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * MemberControllerV1 üçün web-slice testi: servis mock edilir, verilənlər bazası istifadə olunmur. Validasiya,
 * HTTP status kodları və JSON cavabları yoxlanılır.
 */
class MemberControllerV1Test extends WebSliceTestBase {

    private static final MemberResponseV1 MEMBER = new MemberResponseV1(7L, "Aysel Məmmədova", "aysel@example.az", true,
            Instant.parse("2026-11-16T08:30:00Z"));

    @Test
    void createReturns201WithLocation() throws Exception {
        given(memberService.create(new MemberCreateRequestV1("Aysel Məmmədova", "Aysel@Example.az"))).willReturn(MEMBER);

        mvc.perform(post("/api/v1/members").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"Aysel Məmmədova\",\"email\":\"Aysel@Example.az\"}"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "http://localhost/api/v1/members/7"))
                .andExpect(jsonPath("$.id").value(7))
                .andExpect(jsonPath("$.fullName").value("Aysel Məmmədova"))
                .andExpect(jsonPath("$.email").value("aysel@example.az"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"fullName\":\"\",\"email\":\"a@b.az\"}|fullName",
            "{\"fullName\":\"  \",\"email\":\"a@b.az\"}|fullName",
            "{\"email\":\"a@b.az\"}|fullName",
            "{\"fullName\":\"A\"}|email",
            "{\"fullName\":\"A\",\"email\":\"\"}|email",
            "{\"fullName\":\"A\",\"email\":\"not-an-email\"}|email",
            "{\"fullName\":\"A\",\"email\":\"a@b\"}|email",
            "{\"fullName\":\"A\",\"email\":\"a b@c.az\"}|email"
    })
    void createRejectsInvalidFields(String spec) throws Exception {
        String[] parts = spec.split("\\|");
        var result = mvc.perform(post("/api/v1/members").contentType(MediaType.APPLICATION_JSON).content(parts[0]))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[*].field", hasItem(parts[1])))
                .andReturn();
        assertNoLeak(result);
        verify(memberService, never()).create(any());
    }

    @Test
    void oversizedFieldsAreRejected() throws Exception {
        String email = "a".repeat(250) + "@b.az"; // 255 > 254
        mvc.perform(post("/api/v1/members").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"" + "n".repeat(256) + "\",\"email\":\"" + email + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[?(@.field=='email')].message", hasItem("Uzunluq 254 simvoldan çox ola bilməz")))
                .andExpect(jsonPath("$.errors[?(@.field=='fullName')].message", hasItem("Uzunluq 255 simvoldan çox ola bilməz")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"id", "createdAt", "role"})
    void serverOwnedAndUnknownPropertiesAreRejected(String property) throws Exception {
        mvc.perform(post("/api/v1/members").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"A\",\"email\":\"a@b.az\",\"" + property + "\":\"x\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"))
                .andExpect(jsonPath("$.errors[0].field").value(property));
        verify(memberService, never()).create(any());
    }

    @Test
    void getAndList() throws Exception {
        given(memberService.get(7L)).willReturn(MEMBER);
        given(memberService.search(any(), any(), any())).willReturn(new PageResponse<>(List.of(MEMBER), 0, 20, 1, 1));

        mvc.perform(get("/api/v1/members/7")).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(7));
        mvc.perform(get("/api/v1/members")).andExpect(status().isOk()).andExpect(jsonPath("$.content[0].id").value(7));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-3", "seven"})
    void invalidPathIdIsInvalidParameter(String id) throws Exception {
        mvc.perform(get("/api/v1/members/" + id))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.errors[0].field").value("id"));
        verify(memberService, never()).get(anyLong());
    }

    @Test
    void invalidPageSizeIsInvalidParameter() throws Exception {
        mvc.perform(get("/api/v1/members").param("size", "101"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.errors[0].field").value("size"))
                .andExpect(jsonPath("$.errors[0].message").value("Ən çox 100 ola bilər"));
    }
}
