package az.library.management.config;

import az.library.management.controller.ApiExamples;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.HeaderParameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * OpenAPI document served at {@code /v3/api-docs}, with Swagger UI at {@code /swagger-ui.html}. Endpoint-specific
 * 2xx/400/404/409 responses are declared on the controllers. This class adds the parts every operation shares: the
 * {@code Accept-Language} header and the 500/503 problem responses.
 */
@Configuration(proxyBeanMethods = false)
public class OpenApiConfig {

    static final String PROBLEM_JSON = "application/problem+json";
    static final String PROBLEM_SCHEMA_REF = "#/components/schemas/Problem";

    private static final Map<String, String> PAGE_EXAMPLES = Map.of(
            "listBooks", ApiExamples.BOOK_PAGE,
            "listMembers", ApiExamples.MEMBER_PAGE,
            "listLoans", ApiExamples.LOAN_PAGE);

    static final String DESCRIPTION = """
            REST API for a small library: books, members and loans.

            **Business rules**
            - A member may hold at most **3 ACTIVE loans**. A 4th borrow is rejected with `409 LOAN_LIMIT_REACHED`.
            - A book can be borrowed only while `availableCopies > 0`; otherwise the response is `409 BOOK_UNAVAILABLE`. \
            When both rules fail, `BOOK_UNAVAILABLE` is reported.
            - Borrowing decrements `availableCopies` and returning increments it, atomically and safely under concurrent \
            requests. A loan can be returned once; a second return is `409 LOAN_ALREADY_RETURNED`.
            - `id`, `availableCopies`, `status`, `borrowDate`, `returnDate` and `createdAt` are **server-owned**. Sending \
            them, or any other unknown property, is `400 MALFORMED_REQUEST`.
            - Lists are paged (`page` 0-100000, `size` 1-100, default 20) and ordered by `id` ascending.

            **Time**
            - `borrowDate` and `returnDate` are calendar dates (`yyyy-MM-dd`) in the business time zone **Asia/Baku** \
            (UTC+4). `createdAt` and `timestamp` are UTC instants (ISO-8601).

            **Language**
            - Error messages (`detail` and `errors[].message`) are localised from the `Accept-Language` header. The \
            supported languages are `az` (Azerbaijani, **default**) and `en` (English). Regional variants resolve to \
            their language (`en-US` gives `en`). A missing, malformed or unsupported header gives `az`. Error \
            responses carry `Content-Language`.

            **Errors**
            - Every error is RFC 9457 `application/problem+json` with `type` (`urn:library:error:<code>`), `title`, \
            `status`, `detail`, `instance`, `code`, `timestamp` and, for field problems, `errors[{field, message}]`. \
            Branch on `code`, never on `detail`.
            - `503 CONCURRENCY_TIMEOUT` (with `Retry-After: 1`): a lock wait, deadlock or statement timeout. The \
            request was rolled back and **is safe to retry**.
            - `503 DATABASE_UNAVAILABLE`: the database could not be reached or the connection was lost. Reads can be \
            retried. For a write the outcome **may be unknown**, because the connection may have dropped during \
            commit. Re-read the resource before retrying (for example `GET /api/v1/loans?memberId=...` before \
            retrying a borrow).
            - `500 INTERNAL_ERROR`: the outcome may be unknown. Re-read before retrying a write.
            """;

    @Bean
    public OpenAPI libraryOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Library Management API")
                        .version("1.0.0")
                        .description(DESCRIPTION))
                .components(new Components());
    }

    /** Adds the Accept-Language header parameter and the shared 500/503 responses to every operation. */
    @Bean
    public OperationCustomizer commonResponsesCustomizer() {
        return (operation, handlerMethod) -> {
            operation.addParametersItem(new HeaderParameter()
                    .name("Accept-Language")
                    .required(false)
                    .description("Response language for error messages: az (default) or en. Anything else gives az.")
                    .schema(new StringSchema()._enum(java.util.List.of("az", "en"))._default("az"))
                    .example("az"));

            ApiResponses responses = operation.getResponses() == null ? new ApiResponses() : operation.getResponses();

            // List endpoints: springdoc infers the typed page schema (e.g. PageResponseBookResponse) from the return
            // type only when the annotation declares no content, so the example is attached here.
            String pageExample = PAGE_EXAMPLES.get(operation.getOperationId());
            ApiResponse ok = responses.get("200");
            if (pageExample != null && ok != null && ok.getContent() != null) {
                ok.getContent().values().forEach(media -> media.setExample(parse(pageExample)));
            }
            responses.computeIfAbsent("500", code -> problemResponse(
                    "Unexpected server error. The outcome may be unknown, so re-read before retrying.",
                    Map.of("INTERNAL_ERROR", ApiExamples.INTERNAL_ERROR)));
            responses.computeIfAbsent("503", code -> problemResponse(
                            "Temporarily unavailable. CONCURRENCY_TIMEOUT (Retry-After: 1): rolled back, safe to "
                                    + "retry. DATABASE_UNAVAILABLE: for writes the outcome may be unknown, so "
                                    + "re-read before retrying.",
                            orderedMap("CONCURRENCY_TIMEOUT", ApiExamples.CONCURRENCY_TIMEOUT,
                                    "DATABASE_UNAVAILABLE", ApiExamples.DATABASE_UNAVAILABLE))
                    .addHeaderObject("Retry-After", new Header()
                            .description("Seconds to wait before retrying (present for CONCURRENCY_TIMEOUT)")
                            .schema(new Schema<Integer>().type("integer").example(1))));
            operation.setResponses(responses);
            return operation;
        };
    }

    private static ApiResponse problemResponse(String description, Map<String, String> examples) {
        MediaType mediaType = new MediaType().schema(new Schema<>().$ref(PROBLEM_SCHEMA_REF));
        examples.forEach((name, json) -> mediaType.addExamples(name, new Example().value(parse(json))));
        return new ApiResponse().description(description).content(new Content().addMediaType(PROBLEM_JSON, mediaType));
    }

    private static Map<String, String> orderedMap(String k1, String v1, String k2, String v2) {
        Map<String, String> map = new LinkedHashMap<>();
        map.put(k1, v1);
        map.put(k2, v2);
        return map;
    }

    private static Object parse(String json) {
        try {
            return Json.mapper().readTree(json);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }
}
