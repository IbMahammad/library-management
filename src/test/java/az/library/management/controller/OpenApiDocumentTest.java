package az.library.management.controller;

import az.library.management.config.LocaleConfig;
import az.library.management.config.OpenApiConfig;
import az.library.management.service.BooksService;
import az.library.management.service.LoansService;
import az.library.management.service.MembersService;
import org.junit.jupiter.api.Test;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.core.properties.SpringDocConfigProperties;
import org.springdoc.core.properties.SwaggerUiConfigProperties;
import org.springdoc.core.properties.SwaggerUiOAuthProperties;
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration;
import org.springdoc.webmvc.ui.SwaggerConfig;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Renders the real OpenAPI document and Swagger UI redirect inside a web slice (springdoc auto-config imported). */
@WebMvcTest(controllers = {BookControllerV1.class, MemberControllerV1.class, LoanControllerV1.class})
@Import({LocaleConfig.class, OpenApiConfig.class})
@ImportAutoConfiguration({SpringDocConfiguration.class, SpringDocConfigProperties.class,
        SpringDocWebMvcConfiguration.class, SwaggerConfig.class, SwaggerUiConfigProperties.class,
        SwaggerUiOAuthProperties.class})
class OpenApiDocumentTest {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private BooksService bookService;

    @MockitoBean
    private MembersService memberService;

    @MockitoBean
    private LoansService loanService;

    private static final String EX = "content['application/problem+json'].examples";

    @Test
    void apiDocsDescribeTheContract() throws Exception {
        MvcResult result = mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("Library Management API"))
                .andExpect(jsonPath("$.info.version").value("1.0.0"))
                .andExpect(jsonPath("$.info.description", containsString("Asia/Baku")))
                .andExpect(jsonPath("$.info.description", containsString("Accept-Language")))
                .andExpect(jsonPath("$.info.description", containsString("3 ACTIVE loans")))
                // borrow: 201 + documented 409s with the exact Azerbaijani messages
                .andExpect(jsonPath("$.paths['/api/v1/loans'].post.responses['201']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/loans'].post.responses['409']." + EX + ".BOOK_UNAVAILABLE.value.detail")
                        .value("Kitab hal-hazırda mövcud deyil"))
                .andExpect(jsonPath("$.paths['/api/v1/loans'].post.responses['409']." + EX + ".LOAN_LIMIT_REACHED.value.detail")
                        .value("Maksimum götürmə limitinə çatmısınız"))
                .andExpect(jsonPath("$.paths['/api/v1/loans'].post.responses['409']." + EX + ".LOAN_LIMIT_REACHED.value.code")
                        .value("LOAN_LIMIT_REACHED"))
                .andExpect(jsonPath("$.paths['/api/v1/loans/{id}/return'].post.responses['409']." + EX
                        + ".LOAN_ALREADY_RETURNED.value.detail").value("Bu kitab artıq qaytarılıb"))
                .andExpect(jsonPath("$.paths['/api/v1/loans'].post.responses['400']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/loans'].post.responses['404']").exists())
                // shared responses on every operation
                .andExpect(jsonPath("$.paths['/api/v1/loans'].post.responses['503']." + EX
                        + ".CONCURRENCY_TIMEOUT.value.code").value("CONCURRENCY_TIMEOUT"))
                .andExpect(jsonPath("$.paths['/api/v1/loans'].post.responses['503'].headers['Retry-After']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/books'].get.responses['500']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/members/{id}'].get.responses['404']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/books'].post.parameters[*].name", hasItem("Accept-Language")))
                .andExpect(jsonPath("$.components.schemas.Problem.properties.code").exists())
                .andExpect(jsonPath("$.components.schemas.CreateBookRequest.additionalProperties").value(false))
                .andReturn();

        JsonNode doc = JsonMapper.builder().build()
                .readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        Set<String> allowed = Set.of("200", "201", "400", "404", "409", "500", "503");
        Set<String> operationIds = new HashSet<>();
        int operations = 0;
        for (Map.Entry<String, JsonNode> path : doc.get("paths").properties()) {
            for (Map.Entry<String, JsonNode> op : path.getValue().properties()) {
                operations++;
                operationIds.add(op.getValue().get("operationId").asString());
                Set<String> codes = new HashSet<>(op.getValue().get("responses").propertyNames());
                // The advice is @Hidden, so springdoc must not add generic responses from the @ExceptionHandler
                // methods. Every operation documents only codes we actually return, plus the shared 500/503.
                assertThat(codes).as("%s %s", op.getKey(), path.getKey())
                        .isSubsetOf(allowed).contains("400", "500", "503");
            }
        }
        assertThat(operations).isEqualTo(10);
        // List responses are typed pages (PageResponse<BookResponse> etc.), not an untyped generic envelope.
        Map<String, String> expectedItems = Map.of("/api/v1/books", "Book", "/api/v1/members", "Member",
                "/api/v1/loans", "Loan");
        expectedItems.forEach((path, item) -> {
            String ref = doc.get("paths").get(path).get("get").get("responses").get("200").get("content")
                    .get("application/json").get("schema").get("$ref").asString();
            JsonNode pageSchema = doc.get("components").get("schemas").get(ref.substring(ref.lastIndexOf('/') + 1));
            assertThat(pageSchema.at("/properties/content/items/$ref").asString())
                    .as(path).isEqualTo("#/components/schemas/" + item);
            assertThat(doc.get("paths").get(path).get("get").at("/responses/200/content/application~1json/example/content/0/id")
                    .isNumber()).as(path + " example").isTrue();
        });
        assertThat(operationIds).containsExactlyInAnyOrder("createBook", "getBook", "listBooks", "createMember",
                "getMember", "listMembers", "borrowBook", "returnLoan", "getLoan", "listLoans");
    }

    @Test
    void swaggerUiIsServed() throws Exception {
        mvc.perform(get("/swagger-ui.html"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", containsString("/swagger-ui/index.html")));
    }
}
