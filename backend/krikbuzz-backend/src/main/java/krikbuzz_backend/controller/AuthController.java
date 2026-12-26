package krikbuzz_backend.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import krikbuzz_backend.dto.AuthResponse;
import krikbuzz_backend.dto.LoginRequest;
import krikbuzz_backend.dto.SignupRequest;
import krikbuzz_backend.dto.UserResponse;
import krikbuzz_backend.security.AuthRateLimiter;
import krikbuzz_backend.security.AuthenticatedUser;
import krikbuzz_backend.service.AuthService;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;
    private final AuthRateLimiter authRateLimiter;

    public AuthController(AuthService authService, AuthRateLimiter authRateLimiter) {
        this.authService = authService;
        this.authRateLimiter = authRateLimiter;
    }

    @PostMapping("/signup")
    @ResponseStatus(HttpStatus.CREATED)
    public AuthResponse signup(
            @Valid @RequestBody SignupRequest request,
            HttpServletRequest servletRequest) {
        enforceRateLimit("signup", servletRequest);
        return authService.signup(request);
    }

    @PostMapping("/login")
    public AuthResponse login(
            @Valid @RequestBody LoginRequest request,
            HttpServletRequest servletRequest) {
        enforceRateLimit("login", servletRequest);
        return authService.login(request);
    }

    @GetMapping("/me")
    public UserResponse me(@AuthenticationPrincipal AuthenticatedUser principal) {
        if (principal == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        // JwtAuthenticationFilter already loads the live User row from DB on every request;
        // construct UserResponse directly to avoid a duplicate users.findById query/transaction.
        return new UserResponse(
                principal.id(),
                principal.email(),
                principal.name(),
                principal.role().name()
        );
    }

    private void enforceRateLimit(String action, HttpServletRequest request) {
        // Strictly use servlet remoteAddr; never trust arbitrary client-supplied forwarded headers.
        String remoteAddr = request != null ? request.getRemoteAddr() : "unknown";
        if (!authRateLimiter.tryAcquire(action, remoteAddr)) {
            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "Too many authentication requests. Please try again later."
            );
        }
    }
}
