package az.library.management.config;

import az.library.management.model.response.ErrorResponse;
import io.swagger.v3.core.converter.AnnotatedType;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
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

import java.util.List;

/**
 * OpenAPI document ({@code /v3/api-docs}, Swagger UI at {@code /swagger-ui.html}).
 *
 * <p>springdoc infers paths, parameters, request bodies and success schemas from the controllers. Controllers declare
 * only what it cannot know: the success status when it is not 200, and their business errors (404/409) as a short
 * description. This class adds what every operation shares: the {@code Accept-Language} header, the 400/500/503
 * responses, and the Problem schema on every error response.
 */
@Configuration(proxyBeanMethods = false)
public class OpenApiConfig {

    static final String PROBLEM_JSON = "application/problem+json";
    static final String PROBLEM_SCHEMA_REF = "#/components/schemas/Problem";

    static final String DESCRIPTION = """
            REST API for a small library: books, members, loans and the librarian's catalogue/stock administration.

            **Access**
            - There is **no authentication**: every endpoint, including the administrative ones (edit, archive, \
            deactivate, stock adjustments, delete), can be called by anyone who can reach the API. It is meant to be \
            published on `127.0.0.1` only. Add authentication before exposing it more widely.
            - A web page open in the same browser could send the body-less `POST .../archive`, `.../deactivate`, \
            `.../reactivate` and `.../return` requests (cross-site form posts). `PUT`, `DELETE` and JSON `POST` \
            requests are stopped by the browser's CORS preflight.

            **Business rules**
            - A member may hold at most **3 ACTIVE loans**. A 4th borrow is rejected with `409 LOAN_LIMIT_REACHED`.
            - A book can be borrowed only while `availableCopies > 0`; otherwise the response is `409 BOOK_UNAVAILABLE`. \
            When both rules fail, `BOOK_UNAVAILABLE` is reported.
            - Archived books and inactive members cannot start new loans (`409 BOOK_ARCHIVED`, `409 MEMBER_INACTIVE`); \
            existing loans can always be returned.
            - Borrowing decrements `availableCopies` and returning increments it, atomically and safely under concurrent \
            requests. A loan can be returned once; a second return is `409 LOAN_ALREADY_RETURNED`.
            - Stock changes outside lending go through `POST /api/v1/books/{id}/stock-adjustments` (with a reason); \
            only copies on the shelf can be withdrawn.
            - `id`, `availableCopies`, `totalCopies` (after creation), `archived`, `active`, `status`, `borrowDate`, \
            `returnDate` and `createdAt` are **server-owned**. Sending them, or any other unknown property, is \
            `400 MALFORMED_REQUEST`.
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
        // No controller method returns ErrorResponse, so its schemas (Problem, FieldViolation) are registered here.
        Components components = new Components();
        ModelConverters.getInstance(true).readAll(new AnnotatedType(ErrorResponse.class)).forEach(components::addSchemas);
        return new OpenAPI()
                .info(new Info().title("Library Management API").version("1.0.0").description(DESCRIPTION))
                .components(components);
    }

    @Bean
    public OperationCustomizer commonResponsesCustomizer() {
        return (operation, handlerMethod) -> {
            operation.addParametersItem(new HeaderParameter()
                    .name("Accept-Language")
                    .required(false)
                    .description("Response language for error messages: az (default) or en. Anything else gives az.")
                    .schema(new StringSchema()._enum(List.of("az", "en"))._default("az"))
                    .example("az"));

            ApiResponses responses = operation.getResponses() == null ? new ApiResponses() : operation.getResponses();
            // Every operation takes some input (path id, query parameters or a body), so every one can answer 400.
            responses.computeIfAbsent("400", code -> new ApiResponse().description(
                    "Invalid input. Path or query parameter: INVALID_PARAMETER. Request body (where the operation has "
                            + "one): VALIDATION_FAILED, or MALFORMED_REQUEST for unreadable JSON or an unknown or "
                            + "server-owned property."));
            responses.computeIfAbsent("500", code -> new ApiResponse().description(
                    "INTERNAL_ERROR. The outcome may be unknown, so re-read before retrying a write."));
            responses.computeIfAbsent("503", code -> new ApiResponse()
                    .description("CONCURRENCY_TIMEOUT (Retry-After: 1): rolled back, safe to retry. "
                            + "DATABASE_UNAVAILABLE: for writes the outcome may be unknown, so re-read before retrying.")
                    .addHeaderObject("Retry-After", new Header()
                            .description("Seconds to wait before retrying (present for CONCURRENCY_TIMEOUT)")
                            .schema(new Schema<Integer>().type("integer").example(1))));

            // Error responses on the controllers carry only a description; springdoc would otherwise show the
            // operation's success schema for them. Every error body is a Problem.
            responses.forEach((code, response) -> {
                if (code.startsWith("4") || code.startsWith("5")) {
                    response.setContent(new Content().addMediaType(PROBLEM_JSON,
                            new MediaType().schema(new Schema<>().$ref(PROBLEM_SCHEMA_REF))));
                }
            });
            operation.setResponses(responses);
            return operation;
        };
    }
}
