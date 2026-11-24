package az.library.management.controller;

import az.library.management.model.request.LoginRequestV1;
import az.library.management.model.response.LoginResponseV1;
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

/** Login endpoint (/api/v1/auth/login): exchanges a username and password for a bearer token. Public. */
@Tag(name = "Auth", description = "Log in to get a bearer token")
@RestController
@RequiredArgsConstructor
@RequestMapping(path = "/api/v1/auth", produces = MediaType.APPLICATION_JSON_VALUE)
public class AuthControllerV1 {

    private final AuthService authService;

    @Operation(operationId = "login", summary = "Log in",
            description = "Returns a JWT valid for expiresIn seconds. Wrong username and wrong password give the same "
                    + "401. After 5 failed attempts for one IP and username within 15 minutes the answer is 429.")
    @SecurityRequirements
    @ApiResponse(responseCode = "200", description = "OK")
    @ApiResponse(responseCode = "401", description = "UNAUTHORIZED: wrong username or password")
    @ApiResponse(responseCode = "429", description = "TOO_MANY_ATTEMPTS")
    @PostMapping(path = "/login", consumes = MediaType.APPLICATION_JSON_VALUE)
    public LoginResponseV1 login(@Valid @RequestBody LoginRequestV1 request, HttpServletRequest http) {
        // The direct peer address; X-Forwarded-For is not trusted because any client can set it.
        return authService.login(request, http.getRemoteAddr());
    }
}
