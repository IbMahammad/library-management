package az.library.management.controller;

import az.library.management.config.LocaleConfig;
import az.library.management.config.TimeConfig;
import az.library.management.config.WebConfig;
import az.library.management.security.SecurityConfig;
import az.library.management.security.SecurityProblemHandler;
import az.library.management.service.AuthService;
import az.library.management.service.AuthorService;
import az.library.management.service.BookService;
import az.library.management.service.LoanService;
import az.library.management.service.MemberService;
import az.library.management.service.StockAdjustmentService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * Shared web-slice configuration (one cached context): the controllers, the exception handler, the real security
 * rules, the application's locale resolver and CurrentUser resolver, with mocked services. Every request runs as a
 * LIBRARIAN unless a test adds {@code .with(member(id))} or {@code .with(anonymous())}.
 */
@WebMvcTest(controllers = {BookController.class, AuthorController.class, MemberController.class, LoanController.class,
        AuthController.class})
@Import({LocaleConfig.class, WebConfig.class, TimeConfig.class, SecurityConfig.class, SecurityProblemHandler.class,
        WebSliceTestBase.LibrarianByDefault.class})
@TestPropertySource(properties = "library.security.jwt-secret=web-slice-test-secret-0123456789-abcdefghij")
public abstract class WebSliceTestBase {

    /** Strings that must never appear in an error body. */
    protected static final List<String> FORBIDDEN_IN_BODY = List.of(
            "Exception", "exception", "SQL", "sql", "select ", "insert into", "uq_", "constraint", "PSQL", "password",
            "secret", "org.springframework", "org.hibernate", "jakarta.", "tools.jackson", "az.library", "\tat ",
            "stackTrace", "trace");

    @Autowired
    protected MockMvc mvc;

    @MockitoBean
    protected BookService bookService;

    @MockitoBean
    protected AuthorService authorService;

    @MockitoBean
    protected MemberService memberService;

    @MockitoBean
    protected LoanService loanService;

    @MockitoBean
    protected StockAdjustmentService stockService;

    @MockitoBean
    protected AuthService authService;

    /** A verified token of the librarian, as the JWT filter would produce it. */
    public static JwtRequestPostProcessor librarian() {
        return jwt().jwt(token -> token.subject("librarian").claim("role", "LIBRARIAN"))
                .authorities(new SimpleGrantedAuthority("ROLE_LIBRARIAN"));
    }

    /** A verified token of a MEMBER acting for {@code memberId}. */
    public static JwtRequestPostProcessor member(long memberId) {
        return jwt().jwt(token -> token.subject("member" + memberId).claim("role", "MEMBER").claim("memberId", memberId))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBER"));
    }

    @TestConfiguration
    static class LibrarianByDefault {

        @Bean
        MockMvcBuilderCustomizer librarianByDefault() {
            return builder -> builder.defaultRequest(get("/").with(librarian()));
        }
    }

    protected static String body(MvcResult result) throws Exception {
        return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    protected static void assertNoLeak(MvcResult result) throws Exception {
        String body = body(result);
        for (String forbidden : FORBIDDEN_IN_BODY) {
            assertThat(body).as("error body must not contain '%s'", forbidden).doesNotContain(forbidden);
        }
    }
}
