package az.library.management.security;

import az.library.management.config.LocaleConfig.AcceptLanguageLocaleResolver;
import az.library.management.exceptions.ErrorCode;
import az.library.management.model.response.ErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.Locale;

/**
 * Writes 401 UNAUTHORIZED (no or invalid token) and 403 FORBIDDEN (wrong role) in the same RFC 9457 format as every
 * other error. Needed because these happen in the security filter chain, before Spring MVC and its exception handler.
 */
@Component
@RequiredArgsConstructor
public class SecurityProblemHandler implements AuthenticationEntryPoint, AccessDeniedHandler {

    private final MessageSource messageSource;
    private final JsonMapper jsonMapper;

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException ex)
            throws IOException {
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        write(request, response, ErrorCode.UNAUTHORIZED);
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException ex)
            throws IOException {
        write(request, response, ErrorCode.FORBIDDEN);
    }

    private void write(HttpServletRequest request, HttpServletResponse response, ErrorCode code) throws IOException {
        Locale locale = AcceptLanguageLocaleResolver.resolve(request.getHeader(HttpHeaders.ACCEPT_LANGUAGE));
        String detail = messageSource.getMessage(code.messageKey(), null, code.name(), locale);
        response.setStatus(code.status().value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setHeader(HttpHeaders.CONTENT_LANGUAGE, locale.toLanguageTag());
        jsonMapper.writeValue(response.getOutputStream(), ErrorResponse.of(code, request.getRequestURI(), detail, null));
    }
}
