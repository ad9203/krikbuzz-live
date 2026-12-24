package krikbuzz_backend.controller;

import krikbuzz_backend.entity.Match;
import krikbuzz_backend.entity.Role;
import krikbuzz_backend.entity.User;
import krikbuzz_backend.repository.BallRepository;
import krikbuzz_backend.repository.MatchRepository;
import krikbuzz_backend.repository.RoleChangeAuditRepository;
import krikbuzz_backend.repository.UserRepository;
import krikbuzz_backend.security.JwtService;
import krikbuzz_backend.service.AuthService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RoleChangeAuditRepository auditRepository;

    @Autowired
    private MatchRepository matchRepository;

    @Autowired
    private BallRepository ballRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private AuthService authService;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        auditRepository.deleteAll();
        ballRepository.deleteAll();
        matchRepository.deleteAll();
        userRepository.deleteAll();
        matchRepository.save(new Match("demo", "India", "Australia"));
    }

    @Test
    void signupHashesPasswordNormalizesEmailAndIgnoresClientRole() throws Exception {
        var result = mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "  Fan.One@Example.COM ",
                                  "password": "StrongPassword123!",
                                  "name": "Priya",
                                  "role": "ADMIN"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.token").isNotEmpty())
                .andExpect(jsonPath("$.user.email").value("fan.one@example.com"))
                .andExpect(jsonPath("$.user.name").value("Priya"))
                .andExpect(jsonPath("$.user.role").value("FAN"))
                .andExpect(jsonPath("$.user.passwordHash").doesNotExist())
                .andReturn();

        User saved = userRepository.findByEmail("fan.one@example.com").orElseThrow();
        assertEquals(Role.FAN, saved.getRole());
        assertNotEquals("StrongPassword123!", saved.getPasswordHash());
        assertTrue(passwordEncoder.matches("StrongPassword123!", saved.getPasswordHash()));

        // Duplicate email (different casing) returns 409
        mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "FAN.ONE@example.com",
                                  "password": "AnotherPassword123!",
                                  "name": "Duplicate"
                                }
                                """))
                .andExpect(status().isConflict());

        // Login works with original password & normalized email
        String token = extractToken(result.getResponse().getContentAsString());
        mockMvc.perform(get("/api/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("fan.one@example.com"))
                .andExpect(jsonPath("$.role").value("FAN"));
    }

    @Test
    void loginRejectsBadCredentialsAndInvalidOrExpiredJwtReturns401() throws Exception {
        mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"user@example.com","password":"Password123!","name":"Rohan"}
                                """))
                .andExpect(status().isCreated());

        // Wrong password
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"user@example.com","password":"WrongPassword!"}
                                """))
                .andExpect(status().isUnauthorized());

        // Unknown email
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"nobody@example.com","password":"Password123!"}
                                """))
                .andExpect(status().isUnauthorized());

        // Valid login
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"USER@example.com","password":"Password123!"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").isNotEmpty())
                .andExpect(jsonPath("$.user.role").value("FAN"));

        // Anonymous /api/auth/me -> 401
        mockMvc.perform(get("/api/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        // Invalid token -> 401
        mockMvc.perform(get("/api/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer invalid.jwt.token"))
                .andExpect(status().isUnauthorized());

        // Expired token -> 401
        User user = userRepository.findByEmail("user@example.com").orElseThrow();
        JwtService expiredIssuer = createTestJwtService(Instant.now().minusSeconds(7200), 60_000);
        // Use matching secret with application-test.properties
        String expiredToken = expiredIssuer.generateToken(user);
        mockMvc.perform(get("/api/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + expiredToken))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void enforcesRolesOnSimulateAndBallWriteWhilePublicRoutesStayOpen() throws Exception {
        // Public routes work without auth
        mockMvc.perform(get("/api/health")).andExpect(status().isOk());
        mockMvc.perform(get("/api/matches")).andExpect(status().isOk());
        mockMvc.perform(get("/api/matches/demo/balls").param("since", "0")).andExpect(status().isOk());

        // Signup FAN
        var fanRes = mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"fan@example.com","password":"Password123!","name":"Fan"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String fanToken = extractToken(fanRes.getResponse().getContentAsString());

        // Controlled ADMIN provisioning (idempotent)
        authService.provisionAdminIfConfigured("admin@example.com", "AdminPass123!", "Admin User");
        authService.provisionAdminIfConfigured("admin@example.com", "AdminPass123!", "Admin User");
        assertEquals(1, userRepository.findAll().stream().filter(u -> u.getRole() == Role.ADMIN).count());

        var adminRes = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"admin@example.com","password":"AdminPass123!"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.role").value("ADMIN"))
                .andReturn();
        String adminToken = extractToken(adminRes.getResponse().getContentAsString());

        // Anonymous simulate -> 401
        mockMvc.perform(post("/api/matches/demo/simulate"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        // FAN simulate -> 403
        mockMvc.perform(post("/api/matches/demo/simulate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));

        // ADMIN simulate on existing match -> 200
        mockMvc.perform(post("/api/matches/demo/simulate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.matchId").value("demo"));

        // ADMIN simulate on unknown match -> 404
        mockMvc.perform(post("/api/matches/missing/simulate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isNotFound());

        // Anonymous POST ball -> 401; FAN POST ball -> 403
        String ballJson = """
                {"innings":1,"overNumber":0,"batterRuns":4,"extraRuns":0,"wicket":false,"legalDelivery":true}
                """;
        mockMvc.perform(post("/api/matches/demo/balls")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(ballJson))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/matches/demo/balls")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(ballJson))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/matches/demo/balls")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(ballJson))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.seq").value(1));
    }

    @Test
    void signupRejectsInvalidPayload() throws Exception {
        mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"not-an-email","password":"short","name":""}
                                """))
                .andExpect(status().isBadRequest());
    }

    @Test
    void signupEndpointRejectsCommonWeakPasswordsAndAcceptsStrongPassword() throws Exception {
        for (String weakPassword : new String[]{
                "password",
                "Password",
                "Password123",
                "Password@",
                "password123"
        }) {
            mockMvc.perform(post("/api/auth/signup")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"name":"Test Fan","email":"testfan@gmail.com","password":"%s"}
                                    """.formatted(weakPassword)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.status").value(400))
                    .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("password")));
        }

        assertFalse(userRepository.existsByEmail("testfan@gmail.com"),
                "Weak password attempts must never create a user account");

        mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Test Fan","email":"testfan@gmail.com","password":"Krikbuzz@2026"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.token").isNotEmpty())
                .andExpect(jsonPath("$.user.email").value("testfan@gmail.com"))
                .andExpect(jsonPath("$.user.role").value("FAN"));
    }

    @Test
    void signupEnforcesEmailAndPasswordRulesWhilePreservingLegacyLogin() throws Exception {
        // Reject malformed emails like user@gmail and user@company
        for (String badEmail : new String[]{"user@gmail", "user@company", "user@example."}) {
            mockMvc.perform(post("/api/auth/signup")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"email":"%s","password":"StrongPassword1!","name":"Fan"}
                                    """.formatted(badEmail)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("email")));
        }

        // Reject weak password with descriptive message
        mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"weak@proton.me","password":"onlylowercase","name":"Fan"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("uppercase")))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("digit")))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("special")));

        // Accept custom college/company domains & Proton/Outlook/Yahoo without allowlist
        for (String validEmail : new String[]{"fan@proton.me", "student@college.ac.in", "dev@my-company.io"}) {
            mockMvc.perform(post("/api/auth/signup")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"email":"%s","password":"StrongPassword1!","name":"Fan","role":"ADMIN"}
                                    """.formatted(validEmail)))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.token").isNotEmpty())
                    .andExpect(jsonPath("$.user.role").value("FAN"));
        }

        // Existing legacy user with a simple password can still log in unchanged
        userRepository.save(new User(
                "legacy@example.com",
                passwordEncoder.encode("simplepw"),
                "Legacy Fan",
                Role.FAN
        ));
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"legacy@example.com","password":"simplepw"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").isNotEmpty())
                .andExpect(jsonPath("$.user.email").value("legacy@example.com"));
    }

    private String extractToken(String json) {
        JsonNode node = objectMapper.readTree(json);
        return node.get("token").asString();
    }

    private JwtService createTestJwtService(Instant now, long expirationMs) throws Exception {
        var ctor = JwtService.class.getDeclaredConstructor(String.class, long.class, ObjectMapper.class, Clock.class);
        ctor.setAccessible(true);
        return ctor.newInstance(
                "test-only-krikbuzz-jwt-secret-key-at-least-32-bytes-long",
                expirationMs,
                objectMapper,
                Clock.fixed(now, ZoneOffset.UTC)
        );
    }
}
