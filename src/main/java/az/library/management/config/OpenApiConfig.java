package az.library.management.config;

import az.library.management.security.CurrentUser;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** OpenAPI document ({@code /v3/api-docs}, Swagger UI at {@code /swagger-ui.html}). Business rules are in README. */
@Configuration(proxyBeanMethods = false)
public class OpenApiConfig {

    private static final String BEARER = "bearerAuth";

    static {
        // CurrentUser comes from the token (CurrentUserArgumentResolver), not from the request: hide it in the docs.
        SpringDocUtils.getConfig().addRequestWrapperToIgnore(CurrentUser.class);
    }

    /** Title and a JWT bearer scheme, so the "Authorize" button in Swagger UI can send the token. */
    @Bean
    public OpenAPI libraryOpenApi() {
        return new OpenAPI()
                .info(new Info().title("Library Management API").version("1.0.0")
                        .description("Books, authors, members and loans; log in, click Authorize and paste the token."))
                .components(new Components().addSecuritySchemes(BEARER, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                // Every operation needs the token unless it declares an empty @SecurityRequirements (login).
                .addSecurityItem(new SecurityRequirement().addList(BEARER));
    }

    /**
     * Lists are always ordered by id (PageResponse.orderedById), so the "sort" parameter of Pageable would do nothing:
     * remove it from every operation. A method-level @Parameter(hidden = true) cannot hide it, because springdoc's
     * Pageable model already annotates its own sort field.
     */
    @Bean
    public OperationCustomizer hideSortParameter() {
        return (operation, handlerMethod) -> {
            if (operation.getParameters() != null) {
                operation.getParameters().removeIf(parameter -> "sort".equals(parameter.getName()));
            }
            return operation;
        };
    }
}
