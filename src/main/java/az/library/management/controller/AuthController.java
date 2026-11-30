package az.library.management.controller;

import az.library.management.model.request.LoginRequest;
import az.library.management.model.response.LoginResponse;
import az.library.management.service.AuthService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Login endpoint (/api/auth/login): exchanges a username and password for a bearer token. Public. */
@Tag(name = "Auth", description = "Log in to get a bearer token")
@RestController
@RequiredArgsConstructor
@RequestMapping(path = "/api/auth", produces = MediaType.APPLICATION_JSON_VALUE)
public class AuthController {

    private final AuthService authService;

    @Operation(summary = "Log in")
    @SecurityRequirements
    @ApiResponse(responseCode = "429", description = "TOO_MANY_ATTEMPTS")
    @PostMapping(path = "/login", consumes = MediaType.APPLICATION_JSON_VALUE)
    public LoginResponse login(@Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        // The direct peer address; X-Forwarded-For is not trusted because any client can set it.
        return authService.login(request, http.getRemoteAddr());
    }
}
