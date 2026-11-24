package az.library.management.security;

import az.library.management.controller.WebSliceTestBase;
import az.library.management.model.response.LoginResponseV1;
import az.library.management.model.response.MemberResponseV1;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import java.time.Instant;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Web-slice test of the URL rules in SecurityConfig and the 401/403 problem bodies. */
class SecurityRulesWebTest extends WebSliceTestBase {

    @Test
    void requestWithoutTokenIs401ProblemInBothLanguages() throws Exception {
        mvc.perform(get("/api/v1/books").with(anonymous()))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.instance").value("/api/v1/books"))
                .andExpect(jsonPath("$.detail").value(
                        "Giriş tələb olunur: istifadəçi adı və şifrə ya da token yanlışdır və ya göndərilməyib"));
        mvc.perform(get("/api/v1/books").with(anonymous()).header("Accept-Language", "en"))
                .andExpect(jsonPath("$.detail").value(
                        "Authentication required: the username and password or the token are wrong or missing"));
    }

    @Test
    void invalidBearerTokenIs401() throws Exception {
        mvc.perform(get("/api/v1/books").with(anonymous()).header("Authorization", "Bearer not-a-jwt"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void memberCallingALibrarianEndpointIs403Problem() throws Exception {
        mvc.perform(post("/api/v1/books").with(member(7)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"T\",\"author\":\"A\",\"totalCopies\":1}"))
                .andExpect(status().isForbidden())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.detail").value("Bu əməliyyat üçün icazəniz yoxdur"));
        mvc.perform(delete("/api/v1/members/7").with(member(7))).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/members").with(member(7))).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/members/7/deactivate").with(member(7))).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/books/1/stock-adjustments").with(member(7))).andExpect(status().isForbidden());
        verifyNoInteractions(bookService, memberService, stockService);
    }

    @Test
    void memberMayReadTheirOwnRecordButALibrarianHasNone() throws Exception {
        given(memberService.me(any())).willReturn(new MemberResponseV1(7L, "Aysel", "aysel@example.az", true, Instant.EPOCH));

        mvc.perform(get("/api/v1/members/me").with(member(7)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(7));
        mvc.perform(get("/api/v1/members/me")).andExpect(status().isForbidden());
    }

    @Test
    void loginIsPublic() throws Exception {
        given(authService.login(any(), anyString())).willReturn(new LoginResponseV1("token", "Bearer", 3600));

        mvc.perform(post("/api/v1/auth/login").with(anonymous()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"librarian\",\"password\":\"x\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("token"))
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value(3600));
    }

    @Test
    void securityHeadersAreSet() throws Exception {
        mvc.perform(get("/api/v1/books").with(anonymous()))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("X-Frame-Options", "DENY"))
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")));
    }
}
