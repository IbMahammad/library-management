package az.library.management.controller;

import az.library.management.config.LocaleConfig;
import az.library.management.service.BooksService;
import az.library.management.service.LoansService;
import az.library.management.service.MembersService;
import az.library.management.service.StockAdjustmentsService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Shared web-slice configuration (one cached context for every slice test): the three controllers, the
 * {@code @RestControllerAdvice}, Boot's Jackson/validation/message-source auto-configuration with
 * {@code application.yaml}, and the application's own locale resolver. Services are mocked.
 */
@WebMvcTest(controllers = {BookControllerV1.class, MemberControllerV1.class, LoanControllerV1.class})
@Import(LocaleConfig.class)
public abstract class WebSliceTestBase {

    /** Strings that must never appear in an error body. */
    protected static final List<String> FORBIDDEN_IN_BODY = List.of(
            "Exception", "exception", "SQL", "sql", "select ", "insert into", "uq_", "constraint", "PSQL", "password",
            "secret", "org.springframework", "org.hibernate", "jakarta.", "tools.jackson", "az.library", "\tat ",
            "stackTrace", "trace");

    @Autowired
    protected MockMvc mvc;

    @MockitoBean
    protected BooksService bookService;

    @MockitoBean
    protected MembersService memberService;

    @MockitoBean
    protected LoansService loanService;

    @MockitoBean
    protected StockAdjustmentsService stockService;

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
