package az.library.management.controller;

import az.library.management.config.LocaleConfig;
import az.library.management.config.OpenApiConfig;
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
import org.junit.jupiter.api.Test;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.core.configuration.SpringDocPageableConfiguration;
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
@WebMvcTest(controllers = {BookController.class, MemberController.class, LoanController.class, AuthController.class,
        AuthorController.class})
@Import({LocaleConfig.class, WebConfig.class, TimeConfig.class, OpenApiConfig.class, SecurityConfig.class,
        SecurityProblemHandler.class})
@TestPropertySource(properties = "library.security.jwt-secret=web-slice-test-secret-0123456789-abcdefghij")
@ImportAutoConfiguration({SpringDocConfiguration.class, SpringDocConfigProperties.class,
        SpringDocPageableConfiguration.class, SpringDocWebMvcConfiguration.class, SwaggerConfig.class,
        SwaggerUiConfigProperties.class, SwaggerUiOAuthProperties.class})
class OpenApiDocumentTest {

    private static final List<String> ENDPOINTS = List.of(
            "POST /api/auth/login",
            "POST /api/books", "GET /api/books", "GET /api/books/{id}", "PUT /api/books/{id}", "PATCH /api/books/{id}",
            "DELETE /api/books/{id}","POST /api/books/{id}/archive", "POST /api/books/{id}/reactivate",
            "POST /api/books/{id}/stock-adjustments", "GET /api/books/{id}/stock-adjustments",
            "POST /api/members", "GET /api/members", "GET /api/members/me", "GET /api/members/{id}",
            "PUT /api/members/{id}", "PATCH /api/members/{id}", "DELETE /api/members/{id}",
            "POST /api/members/{id}/deactivate",
            "POST /api/members/{id}/reactivate",
            "POST /api/loans", "GET /api/loans", "GET /api/loans/{id}", "POST /api/loans/{id}/return",
            "POST /api/authors", "GET /api/authors", "GET /api/authors/{id}", "PUT /api/authors/{id}",
            "DELETE /api/authors/{id}");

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

    @MockitoBean
    private AuthorService authorService;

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
                .andExpect(jsonPath("$.paths['/api/auth/login'].post.security").isArray())
                .andExpect(jsonPath("$.paths['/api/auth/login'].post.security").isEmpty())
                // Request bodies reject unknown properties
                .andExpect(jsonPath("$.components.schemas.CreateBookRequest.additionalProperties").value(false))
                .andExpect(jsonPath("$.components.schemas.UpdateMemberRequest.additionalProperties").value(false))
                .andExpect(jsonPath("$.components.schemas.PatchBookRequest.additionalProperties").value(false))
                .andExpect(jsonPath("$.components.schemas.PatchMemberRequest.additionalProperties").value(false))
                .andReturn();

        JsonNode doc = JsonMapper.builder().build()
                .readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        Map<String, JsonNode> operations = new HashMap<>();
        for (Map.Entry<String, JsonNode> path : doc.get("paths").properties()) {
            for (Map.Entry<String, JsonNode> operation : path.getValue().properties()) {
                operations.put(operation.getKey().toUpperCase() + " " + path.getKey(), operation.getValue());
            }
        }

        // Every endpoint is present, grouped under a tag and with a summary.
        assertThat(operations.keySet()).containsExactlyInAnyOrderElementsOf(ENDPOINTS);
        for (Map.Entry<String, JsonNode> entry : operations.entrySet()) {
            assertThat(entry.getValue().path("summary").asString()).as(entry.getKey() + " summary").isNotBlank();
            assertThat(entry.getValue().path("tags").size()).as(entry.getKey() + " tags").isEqualTo(1);
            // CurrentUser comes from the token, so it must never show up as a request parameter.
            assertThat(parameterNames(entry.getValue())).as(entry.getKey() + " parameters").doesNotContain("user");
        }

        // Every create endpoint answers 201 Created (springdoc cannot read the status inside a ResponseEntity).
        for (String create : List.of("POST /api/books", "POST /api/members", "POST /api/authors", "POST /api/loans",
                "POST /api/books/{id}/stock-adjustments")) {
            assertThat(responseCodes(operations.get(create))).as(create + " responses").containsExactly("201");
            assertThat(operations.get(create).path("responses").path("201").path("content").path("application/json")
                    .path("schema").isMissingNode()).as(create + " 201 body").isFalse();
        }

        // The filters and the paging are documented query parameters.
        assertThat(parameterNames(operations.get("GET /api/books"))).contains("q", "archived", "page", "size");
        assertThat(parameterNames(operations.get("GET /api/members"))).contains("q", "active", "page", "size");
        assertThat(parameterNames(operations.get("GET /api/loans"))).contains("memberId", "status", "overdue", "page");

        // Lists are always ordered by id (PageResponse.orderedById), so "sort" is hidden; page and size stay.
        for (String list : List.of("GET /api/books", "GET /api/members", "GET /api/authors", "GET /api/loans",
                "GET /api/books/{id}/stock-adjustments")) {
            assertThat(parameterNames(operations.get(list))).as(list + " parameters").contains("page", "size");
        }
        for (Map.Entry<String, JsonNode> entry : operations.entrySet()) {
            assertThat(parameterNames(entry.getValue())).as(entry.getKey() + " parameters").doesNotContain("sort");
        }
    }

    private static List<String> responseCodes(JsonNode operation) {
        List<String> codes = new ArrayList<>();
        for (Map.Entry<String, JsonNode> response : operation.get("responses").properties()) {
            codes.add(response.getKey());
        }
        return codes;
    }

    private static List<String> parameterNames(JsonNode operation) {
        List<String> names = new ArrayList<>();
        JsonNode parameters = operation.get("parameters");
        if (parameters != null) {
            for (JsonNode parameter : parameters) {
                names.add(parameter.get("name").asString());
            }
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
