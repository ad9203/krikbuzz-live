package krikbuzz_backend.controller;

import krikbuzz_backend.dto.UserResponse;
import krikbuzz_backend.entity.Role;
import krikbuzz_backend.security.AuthRateLimiter;
import krikbuzz_backend.security.AuthenticatedUser;
import krikbuzz_backend.service.AuthService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class AuthControllerTest {

    @Test
    void meReturnsUserResponseDirectlyFromPrincipalWithoutSecondLookup() {
        AuthService authService = mock(AuthService.class);
        AuthRateLimiter rateLimiter = mock(AuthRateLimiter.class);
        AuthController controller = new AuthController(authService, rateLimiter);

        AuthenticatedUser principal = new AuthenticatedUser(42L, "fan@example.com", "Riya", Role.FAN);
        UserResponse response = controller.me(principal);

        assertEquals(42L, response.id());
        assertEquals("fan@example.com", response.email());
        assertEquals("Riya", response.name());
        assertEquals("FAN", response.role());
        verifyNoInteractions(authService);
    }

    @Test
    void meRejectsNullPrincipalWithUnauthorized() {
        AuthService authService = mock(AuthService.class);
        AuthRateLimiter rateLimiter = mock(AuthRateLimiter.class);
        AuthController controller = new AuthController(authService, rateLimiter);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> controller.me(null));
        assertEquals(HttpStatus.UNAUTHORIZED, ex.getStatusCode());
        verifyNoInteractions(authService);
    }
}
