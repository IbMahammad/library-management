package az.library.management.controller;

import az.library.management.config.LocaleConfig;
import az.library.management.config.OpenApiConfig;
import az.library.management.security.SecurityConfig;
import az.library.management.security.SecurityProblemHandler;
import az.library.management.service.AuthService;
import az.library.management.service.BookService;
import az.library.management.service.LoanService;
import az.library.management.service.MemberService;
import az.library.management.service.StockAdjustmentService;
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
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Renders the real OpenAPI document and Swagger UI redirect inside a web slice (springdoc auto-config imported). */
@WebMvcTest(controllers = {BookControllerV1.class, MemberControllerV1.class, LoanControllerV1.class, AuthControllerV1.class})
@Import({LocaleConfig.class, OpenApiConfig.class, SecurityConfig.class, SecurityProblemHandler.class})
@TestPropertySource(properties = "library.security.jwt-secret=web-slice-test-secret-0123456789-abcdefghij")
@ImportAutoConfiguration({SpringDocConfiguration.class, SpringDocConfigProperties.class,
        SpringDocWebMvcConfiguration.class, SwaggerConfig.class, SwaggerUiConfigProperties.class,
        SwaggerUiOAuthProperties.class})
class OpenApiDocumentTest {

    private static final String PROBLEM_JSON = "application/problem+json";
    private static final String PROBLEM_REF = "#/components/schemas/Problem";

    private static final List<String> ENDPOINTS = List.of(
            "POST /api/v1/auth/login",
            "POST /api/v1/books", "GET /api/v1/books", "GET /api/v1/books/{id}", "PUT /api/v1/books/{id}",
            "DELETE /api/v1/books/{id}", "POST /api/v1/books/{id}/archive", "POST /api/v1/books/{id}/reactivate",
            "POST /api/v1/books/{id}/stock-adjustments", "GET /api/v1/books/{id}/stock-adjustments",
            "POST /api/v1/members", "GET /api/v1/members", "GET /api/v1/members/me", "GET /api/v1/members/{id}",
            "PUT /api/v1/members/{id}", "DELETE /api/v1/members/{id}", "POST /api/v1/members/{id}/deactivate",
            "POST /api/v1/members/{id}/reactivate",
            "POST /api/v1/loans", "GET /api/v1/loans", "GET /api/v1/loans/{id}", "POST /api/v1/loans/{id}/return");

    /** Every business conflict code, on the operation that can return it. */
    private static final Map<String, List<String>> CONFLICTS = Map.of(
            "POST /api/v1/loans", List.of("MEMBER_INACTIVE", "BOOK_ARCHIVED", "BOOK_UNAVAILABLE", "LOAN_LIMIT_REACHED"),
            "POST /api/v1/loans/{id}/return", List.of("LOAN_ALREADY_RETURNED"),
            "POST /api/v1/books", List.of("BOOK_ISBN_ALREADY_EXISTS"),
            "PUT /api/v1/books/{id}", List.of("BOOK_ISBN_ALREADY_EXISTS"),
            "DELETE /api/v1/books/{id}", List.of("BOOK_HAS_HISTORY"),
            "POST /api/v1/books/{id}/stock-adjustments",
            List.of("NOT_ENOUGH_AVAILABLE_COPIES", "TOTAL_COPIES_LIMIT_EXCEEDED"),
            "POST /api/v1/members", List.of("MEMBER_EMAIL_ALREADY_EXISTS"),
            "PUT /api/v1/members/{id}", List.of("MEMBER_EMAIL_ALREADY_EXISTS"),
            "DELETE /api/v1/members/{id}", List.of("MEMBER_HAS_HISTORY"));

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private BookService bookService;

    @MockitoBean
    private MemberService memberService;

    @MockitoBean
    private LoanService loanService;

    @MockitoBean
    private StockAdjustmentService stockService;

    @MockitoBean
    private AuthService authService;

    @Test
    void apiDocsDescribeTheContract() throws Exception {
        MvcResult result = mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("Library Management API"))
                .andExpect(jsonPath("$.info.version").value("1.0.0"))
                // Swagger UI's Authorize button: a bearer scheme required globally...
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.scheme").value("bearer"))
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.bearerFormat").value("JWT"))
                .andExpect(jsonPath("$.security[0].bearerAuth").exists())
                // ...and lifted on login (no lock icon)
                .andExpect(jsonPath("$.paths['/api/v1/auth/login'].post.security").isArray())
                .andExpect(jsonPath("$.paths['/api/v1/auth/login'].post.security").isEmpty())
                .andExpect(jsonPath("$.paths['/api/v1/books'].post.security").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/v1/auth/login'].post.responses['429'].description")
                        .value("TOO_MANY_ATTEMPTS"))
                // Problem schema for error bodies; request bodies reject unknown properties
                .andExpect(jsonPath("$.components.schemas.Problem.properties.code").exists())
                .andExpect(jsonPath("$.components.schemas.FieldViolation.properties.field").exists())
                .andExpect(jsonPath("$.components.schemas.CreateBookRequest.additionalProperties").value(false))
                .andExpect(jsonPath("$.components.schemas.UpdateBookRequest.additionalProperties").value(false))
                .andExpect(jsonPath("$.components.schemas.StockAdjustmentRequest.additionalProperties").value(false))
                .andExpect(jsonPath("$.components.schemas.UpdateMemberRequest.additionalProperties").value(false))
                .andReturn();

        JsonNode doc = JsonMapper.builder().build()
                .readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        Map<String, JsonNode> operations = new HashMap<>();
        for (Map.Entry<String, JsonNode> path : doc.get("paths").properties()) {
            for (Map.Entry<String, JsonNode> op : path.getValue().properties()) {
                operations.put(op.getKey().toUpperCase() + " " + path.getKey(), op.getValue());
            }
        }

        // Every endpoint is present, grouped under a tag and with a summary.
        assertThat(operations.keySet()).containsExactlyInAnyOrderElementsOf(ENDPOINTS);
        operations.forEach((label, op) -> {
            assertThat(op.path("summary").asString()).as(label + " summary").isNotBlank();
            assertThat(op.path("tags").size()).as(label + " tags").isEqualTo(1);
        });

        // Every operation documents exactly one success status, with a JSON body unless it is a 204.
        Map<String, String> nonDefaultSuccess = Map.of("POST /api/v1/books", "201", "POST /api/v1/members", "201",
                "POST /api/v1/loans", "201", "POST /api/v1/books/{id}/stock-adjustments", "201",
                "DELETE /api/v1/books/{id}", "204", "DELETE /api/v1/members/{id}", "204");
        operations.forEach((label, op) -> {
            String expected = nonDefaultSuccess.getOrDefault(label, "200");
            List<String> success = op.get("responses").propertyNames().stream().filter(c -> c.startsWith("2")).toList();
            assertThat(success).as(label + " success").containsExactly(expected);
            JsonNode schema = op.at("/responses/" + expected + "/content/application~1json/schema");
            assertThat(schema.isMissingNode()).as(label + " success body").isEqualTo(expected.equals("204"));
        });

        // Every business 409 code is documented on its operation.
        CONFLICTS.forEach((label, codes) -> assertThat(operations.get(label).at("/responses/409/description").asString())
                .as(label + " 409").contains(codes));

        // Error responses have a Problem body, not the operation's success schema.
        operations.forEach((label, op) -> op.get("responses").properties().forEach(response -> {
            if (response.getKey().startsWith("4") || response.getKey().startsWith("5")) {
                JsonNode content = response.getValue().get("content");
                assertThat(content.propertyNames()).as("%s %s", label, response.getKey()).containsExactly(PROBLEM_JSON);
                assertThat(content.at("/" + PROBLEM_JSON.replace("/", "~1") + "/schema/$ref").asString())
                        .as("%s %s", label, response.getKey()).isEqualTo(PROBLEM_REF);
            }
        }));

        // List responses are typed pages (PageResponse<Book> etc.), not an untyped generic envelope.
        Map<String, String> expectedItems = Map.of("GET /api/v1/books", "Book", "GET /api/v1/members", "Member",
                "GET /api/v1/loans", "Loan", "GET /api/v1/books/{id}/stock-adjustments", "StockAdjustment");
        expectedItems.forEach((label, item) -> {
            String ref = operations.get(label).at("/responses/200/content/application~1json/schema/$ref").asString();
            JsonNode pageSchema = doc.get("components").get("schemas").get(ref.substring(ref.lastIndexOf('/') + 1));
            assertThat(pageSchema).as(label).isNotNull();
            assertThat(pageSchema.at("/properties/content/items/$ref").asString())
                    .as(label).isEqualTo("#/components/schemas/" + item);
        });

        // The filters are documented query parameters.
        assertThat(parameterNames(operations.get("GET /api/v1/books"))).contains("q", "archived");
        assertThat(parameterNames(operations.get("GET /api/v1/members"))).contains("q", "active");
        assertThat(parameterNames(operations.get("GET /api/v1/loans"))).contains("memberId", "status", "overdue");
    }

    private static List<String> parameterNames(JsonNode operation) {
        List<String> names = new ArrayList<>();
        JsonNode parameters = operation.get("parameters");
        if (parameters != null) {
            parameters.forEach(p -> names.add(p.get("name").asString()));
        }
        return names;
    }

    @Test
    void swaggerUiIsServed() throws Exception {
        mvc.perform(get("/swagger-ui.html"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", containsString("/swagger-ui/index.html")));
    }
}
