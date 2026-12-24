package krikbuzz_backend.security;

import krikbuzz_backend.entity.Role;
import krikbuzz_backend.entity.User;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class JwtServiceTest {

    private static final String SECRET = "unit-test-secret-key-must-be-at-least-32-bytes";
    private static final String OTHER_SECRET = "other-test-secret-key-must-be-at-least-32-bytes";
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void generatesAndValidatesValidToken() {
        Instant now = Instant.parse("2026-12-24T12:00:00Z");
        JwtService jwtService = new JwtService(SECRET, 60_000, objectMapper, Clock.fixed(now, ZoneOffset.UTC));
        User user = sampleUser(42L, "fan@example.com", "Asha", Role.FAN);

        String token = jwtService.generateToken(user);
        var claims = jwtService.parseAndValidate(token).orElseThrow();

        assertEquals(42L, claims.userId());
        assertEquals("fan@example.com", claims.email());
        assertEquals("Asha", claims.name());
        assertEquals(Role.FAN, claims.role());
        assertEquals(now.plusSeconds(60), claims.expiresAt());
    }

    @Test
    void rejectsExpiredToken() {
        Instant issuedAt = Instant.parse("2026-12-24T12:00:00Z");
        JwtService issuer = new JwtService(SECRET, 60_000, objectMapper, Clock.fixed(issuedAt, ZoneOffset.UTC));
        String token = issuer.generateToken(sampleUser(1L, "fan@example.com", "Fan", Role.FAN));

        JwtService later = new JwtService(SECRET, 60_000, objectMapper, Clock.fixed(issuedAt.plusSeconds(61), ZoneOffset.UTC));
        assertTrue(later.parseAndValidate(token).isEmpty());
    }

    @Test
    void rejectsTamperedPayloadWrongSecretAndAlgNone() {
        Instant now = Instant.parse("2026-12-24T12:00:00Z");
        JwtService jwtService = new JwtService(SECRET, 60_000, objectMapper, Clock.fixed(now, ZoneOffset.UTC));
        JwtService otherService = new JwtService(OTHER_SECRET, 60_000, objectMapper, Clock.fixed(now, ZoneOffset.UTC));
        String token = jwtService.generateToken(sampleUser(1L, "fan@example.com", "Fan", Role.FAN));

        // Wrong secret
        assertTrue(otherService.parseAndValidate(token).isEmpty());

        // Tampered payload trying to escalate role to ADMIN
        String[] parts = token.split("\\.");
        String forgedPayload = Base64.getUrlEncoder().withoutPadding().encodeToString(
                "{\"sub\":\"1\",\"email\":\"fan@example.com\",\"name\":\"Fan\",\"role\":\"ADMIN\",\"iat\":1798113600,\"exp\":1798117200}"
                        .getBytes(StandardCharsets.UTF_8)
        );
        assertTrue(jwtService.parseAndValidate(parts[0] + "." + forgedPayload + "." + parts[2]).isEmpty());

        // alg: none attack
        String noneHeader = Base64.getUrlEncoder().withoutPadding().encodeToString(
                "{\"alg\":\"none\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8)
        );
        assertTrue(jwtService.parseAndValidate(noneHeader + "." + forgedPayload + ".").isEmpty());

        // Blank / malformed
        assertTrue(jwtService.parseAndValidate("").isEmpty());
        assertTrue(jwtService.parseAndValidate("not.a.jwt.token").isEmpty());
    }

    @Test
    void rejectsMissingOrShortSecret() {
        assertThrows(IllegalStateException.class, () -> new JwtService("", 60_000, objectMapper));
        assertThrows(IllegalStateException.class, () -> new JwtService("too-short", 60_000, objectMapper));
    }

    private User sampleUser(Long id, String email, String name, Role role) {
        User u = new User(email, "hashed", name, role);
        ReflectionTestUtils.setField(u, "id", id);
        return u;
    }
}
