package az.library.management.config;

import az.library.management.model.response.ErrorResponse;
import io.swagger.v3.core.converter.AnnotatedType;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.customizers.GlobalOperationComponentsCustomizer;
import org.springdoc.core.service.GenericResponseService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.web.method.HandlerMethod;

/** OpenAPI document ({@code /v3/api-docs}, Swagger UI at {@code /swagger-ui.html}). Business rules are in README. */
@Configuration(proxyBeanMethods = false)
public class OpenApiConfig {

    private static final String BEARER = "bearerAuth";

    @Bean
    public OpenAPI libraryOpenApi() {
        Components components = new Components()
                .addSecuritySchemes(BEARER, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT"));
        // No controller returns ErrorResponse, so its schemas (Problem, FieldViolation) are registered here.
        ModelConverters.getInstance(true).readAll(new AnnotatedType(ErrorResponse.class)).forEach(components::addSchemas);
        return new OpenAPI()
                .info(new Info().title("Library Management API").version("1.0.0")
                        .description("Books, authors, members and loans; log in, click Authorize and paste the token."))
                .components(components)
                // Every operation needs the token unless it declares an empty @SecurityRequirements (login).
                .addSecurityItem(new SecurityRequirement().addList(BEARER));
    }

    /**
     * Controllers declare only their error responses. springdoc then drops the success response (unless the method has
     * {@code @ResponseStatus}) and gives the errors the success schema, so this restores the one and fixes the other.
     */
    @Bean
    public GlobalOperationComponentsCustomizer successAndProblemResponses(GenericResponseService responseService) {
        return new GlobalOperationComponentsCustomizer() {
            @Override
            public Operation customize(Operation operation, Components components, HandlerMethod handler) {
                ApiResponses responses = operation.getResponses();
                if (responses.keySet().stream().noneMatch(code -> code.startsWith("2"))) {
                    String code = responseService.evaluateResponseStatus(handler.getMethod(), handler.getBeanType(), false);
                    Content body = responseService.buildContent(components, handler.getMethod().getAnnotations(),
                            new String[] {"application/json"}, null, handler.getReturnType().getGenericParameterType());
                    responses.addApiResponse(code, new ApiResponse()
                            .description(HttpStatus.valueOf(Integer.parseInt(code)).getReasonPhrase()).content(body));
                }
                responses.forEach((code, response) -> {
                    if (code.startsWith("4") || code.startsWith("5")) {
                        response.setContent(new Content().addMediaType("application/problem+json",
                                new MediaType().schema(new Schema<>().$ref("#/components/schemas/Problem"))));
                    }
                });
                return operation;
            }

            @Override
            public Operation customize(Operation operation, HandlerMethod handler) {
                return operation;
            }
        };
    }
}
