package az.library.management.controller;

import az.library.management.config.LocaleConfig;
import az.library.management.security.SecurityConfig;
import az.library.management.security.SecurityProblemHandler;
import az.library.management.service.AuthService;
import org.springframework.test.context.TestPropertySource;
import az.library.management.config.OpenApiConfig;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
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
@WebMvcTest(controllers = {BookControllerV1.class, MemberControllerV1.class, LoanControllerV1.class, AuthControllerV1.class})
@Import({LocaleConfig.class, OpenApiConfig.class, SecurityConfig.class, SecurityProblemHandler.class})
@TestPropertySource(properties = "library.security.jwt-secret=web-slice-test-secret-0123456789-abcdefghij")
@ImportAutoConfiguration({SpringDocConfiguration.class, SpringDocConfigProperties.class,
        SpringDocWebMvcConfiguration.class, SwaggerConfig.class, SwaggerUiConfigProperties.class,
        SwaggerUiOAuthProperties.class})
class OpenApiDocumentTest {

    private static final String PROBLEM_JSON = "application/problem+json";
    private static final String PROBLEM_REF = "#/components/schemas/Problem";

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
                .andExpect(jsonPath("$.info.description", containsString("Asia/Baku")))
                .andExpect(jsonPath("$.info.description", containsString("Accept-Language")))
                .andExpect(jsonPath("$.info.description", containsString("3 ACTIVE loans")))
                .andExpect(jsonPath("$.info.description", containsString("Bearer")))
                // Swagger UI's Authorize button: a global bearer requirement, and none on login
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.scheme").value("bearer"))
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.bearerFormat").value("JWT"))
                .andExpect(jsonPath("$.security[0].bearerAuth").exists())
                .andExpect(jsonPath("$.paths['/api/v1/auth/login'].post.responses['403']").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/v1/books'].post.responses['403']").exists())
                // borrow / return: the documented 409s name the exact Azerbaijani messages
                .andExpect(jsonPath("$.paths['/api/v1/loans'].post.responses['409'].description",
                        containsString("Kitab hal-hazırda mövcud deyil")))
                .andExpect(jsonPath("$.paths['/api/v1/loans'].post.responses['409'].description",
                        containsString("Maksimum götürmə limitinə çatmısınız")))
                .andExpect(jsonPath("$.paths['/api/v1/loans'].post.responses['409'].description",
                        containsString("MEMBER_INACTIVE")))
                .andExpect(jsonPath("$.paths['/api/v1/loans'].post.responses['409'].description",
                        containsString("BOOK_ARCHIVED")))
                .andExpect(jsonPath("$.paths['/api/v1/loans/{id}/return'].post.responses['409'].description",
                        containsString("Bu kitab artıq qaytarılıb")))
                .andExpect(jsonPath("$.paths['/api/v1/loans'].post.responses['404']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/books/{id}/stock-adjustments'].post.responses['409'].description",
                        containsString("NOT_ENOUGH_AVAILABLE_COPIES")))
                .andExpect(jsonPath("$.paths['/api/v1/books/{id}/stock-adjustments'].post.responses['409'].description",
                        containsString("TOTAL_COPIES_LIMIT_EXCEEDED")))
                .andExpect(jsonPath("$.paths['/api/v1/books/{id}'].delete.responses['409'].description")
                        .value("BOOK_HAS_HISTORY"))
                .andExpect(jsonPath("$.paths['/api/v1/members/{id}'].delete.responses['409'].description")
                        .value("MEMBER_HAS_HISTORY"))
                .andExpect(jsonPath("$.paths['/api/v1/loans'].post.responses['503'].headers['Retry-After']").exists())
                // schemas
                .andExpect(jsonPath("$.components.schemas.Problem.properties.code").exists())
                .andExpect(jsonPath("$.components.schemas.FieldViolation.properties.field").exists())
                .andExpect(jsonPath("$.components.schemas.FieldViolation.properties.message").exists())
                .andExpect(jsonPath("$.components.schemas.CreateBookRequest.additionalProperties").value(false))
                .andExpect(jsonPath("$.components.schemas.UpdateBookRequest.additionalProperties").value(false))
                .andExpect(jsonPath("$.components.schemas.StockAdjustmentRequest.additionalProperties").value(false))
                .andExpect(jsonPath("$.components.schemas.UpdateMemberRequest.additionalProperties").value(false))
                .andExpect(jsonPath("$.components.schemas.Book.properties.archived.type").value("boolean"))
                .andExpect(jsonPath("$.components.schemas.Member.properties.active.type").value("boolean"))
                .andReturn();

        JsonNode doc = JsonMapper.builder().build()
                .readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        Set<String> allowed = Set.of("200", "201", "204", "400", "401", "403", "404", "409", "429", "500", "503");
        Map<String, JsonNode> byOperationId = new HashMap<>();
        int operations = 0;
        for (Map.Entry<String, JsonNode> path : doc.get("paths").properties()) {
            for (Map.Entry<String, JsonNode> op : path.getValue().properties()) {
                operations++;
                String label = op.getKey() + " " + path.getKey();
                byOperationId.put(op.getValue().get("operationId").asString(), op.getValue());
                JsonNode responses = op.getValue().get("responses");
                Set<String> codes = new HashSet<>(responses.propertyNames());
                // The advice is @Hidden, so springdoc must not add generic responses from the @ExceptionHandler
                // methods. Every operation documents only codes we actually return, plus the shared 400/500/503.
                assertThat(codes).as(label).isSubsetOf(allowed).contains("400", "500", "503");
                assertThat(parameterNames(op.getValue())).as(label).contains("Accept-Language");
                for (Map.Entry<String, JsonNode> response : responses.properties()) {
                    if (response.getKey().startsWith("4") || response.getKey().startsWith("5")) {
                        JsonNode content = response.getValue().get("content");
                        assertThat(content).as("%s %s content", label, response.getKey()).isNotNull();
                        assertThat(content.propertyNames()).as("%s %s content", label, response.getKey())
                                .containsExactly(PROBLEM_JSON);
                        assertThat(content.get(PROBLEM_JSON).get("schema").get("$ref").asString())
                                .as("%s %s schema", label, response.getKey()).isEqualTo(PROBLEM_REF);
                    }
                }
            }
        }
        assertThat(operations).isEqualTo(22);
        assertThat(byOperationId.keySet()).containsExactlyInAnyOrder(
                "createBook", "getBook", "listBooks", "updateBook", "archiveBook", "reactivateBook", "deleteBook",
                "adjustBookStock", "listBookStockAdjustments",
                "createMember", "getMember", "listMembers", "updateMember", "deactivateMember", "reactivateMember",
                "deleteMember", "getMyMember", "login",
                "borrowBook", "returnLoan", "getLoan", "listLoans");

        // Creates answer 201 with a Location header; a stock adjustment is 201 without one (it has no own URL).
        for (String id : List.of("createBook", "createMember", "borrowBook")) {
            JsonNode created = byOperationId.get(id).get("responses").get("201");
            assertThat(created).as(id).isNotNull();
            assertThat(created.at("/headers/Location").isMissingNode()).as(id + " Location").isFalse();
        }
        JsonNode adjusted = byOperationId.get("adjustBookStock").get("responses").get("201");
        assertThat(adjusted).isNotNull();
        assertThat(adjusted.at("/headers/Location").isMissingNode()).isTrue();

        // Deletes answer 204 with no body, never 200.
        for (String id : List.of("deleteBook", "deleteMember")) {
            JsonNode responses = byOperationId.get(id).get("responses");
            assertThat(responses.has("204")).as(id).isTrue();
            assertThat(responses.has("200")).as(id).isFalse();
            assertThat(responses.get("204").has("content")).as(id + " 204 content").isFalse();
        }

        // List responses are typed pages (PageResponse<Book> etc.), not an untyped generic envelope.
        Map<String, String> expectedItems = Map.of("listBooks", "Book", "listMembers", "Member", "listLoans", "Loan",
                "listBookStockAdjustments", "StockAdjustment");
        expectedItems.forEach((id, item) -> {
            String ref = byOperationId.get(id).at("/responses/200/content/application~1json/schema/$ref").asString();
            JsonNode pageSchema = doc.get("components").get("schemas").get(ref.substring(ref.lastIndexOf('/') + 1));
            assertThat(pageSchema).as(id).isNotNull();
            assertThat(pageSchema.at("/properties/content/items/$ref").asString())
                    .as(id).isEqualTo("#/components/schemas/" + item);
        });

        // The search filters are documented query parameters.
        assertThat(parameterNames(byOperationId.get("listBooks"))).contains("q", "archived");
        assertThat(parameterNames(byOperationId.get("listMembers"))).contains("q", "active");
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
