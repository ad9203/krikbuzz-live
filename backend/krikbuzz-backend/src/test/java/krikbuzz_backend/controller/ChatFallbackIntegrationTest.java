package krikbuzz_backend.controller;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import krikbuzz_backend.entity.Match;
import krikbuzz_backend.entity.Role;
import krikbuzz_backend.entity.User;
import krikbuzz_backend.moderation.FallbackChatModerationService;
import krikbuzz_backend.repository.*;
import krikbuzz_backend.security.JwtService;
import krikbuzz_backend.service.ChatRateLimiter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end Spring wiring test for FallbackChatModerationService using local HTTP stubs
 * for both Gemini (primary) and Groq (secondary) — zero real API keys required.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ChatFallbackIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static HttpServer stubServer;
    private static String stubOrigin;

    private static final AtomicInteger geminiStatus = new AtomicInteger(200);
    private static final AtomicReference<String> geminiBody = new AtomicReference<>("");
    private static final AtomicInteger geminiCalls = new AtomicInteger(0);

    private static final AtomicInteger groqStatus = new AtomicInteger(200);
    private static final AtomicReference<String> groqBody = new AtomicReference<>("");
    private static final AtomicInteger groqCalls = new AtomicInteger(0);

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ChatMessageRepository chatMessageRepository;

    @Autowired
    private PredictionRepository predictionRepository;

    @Autowired
    private RoleChangeAuditRepository auditRepository;

    @Autowired
    private BallRepository ballRepository;

    @Autowired
    private MatchRepository matchRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ChatRateLimiter rateLimiter;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private FallbackChatModerationService fallbackModerationService;

    private String fanToken;

    @BeforeAll
    static void startStubServer() throws IOException {
        stubServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stubServer.createContext("/gemini", ChatFallbackIntegrationTest::handleGemini);
        stubServer.createContext("/groq", ChatFallbackIntegrationTest::handleGroq);
        stubServer.start();
        stubOrigin = "http://127.0.0.1:" + stubServer.getAddress().getPort();
    }

    @AfterAll
    static void stopStubServer() {
        if (stubServer != null) {
            stubServer.stop(0);
        }
    }

    @DynamicPropertySource
    static void registerProviderProperties(DynamicPropertyRegistry registry) {
        registry.add("app.moderation.fallback-enabled", () -> "true");
        registry.add("app.gemini.api-key", () -> "stub-gemini-key");
        registry.add("app.gemini.model", () -> "gemini-3.5-flash-lite");
        registry.add("app.gemini.base-url", () -> stubOrigin + "/gemini");
        registry.add("app.gemini.timeout-ms", () -> "2000");
        registry.add("app.groq.api-key", () -> "stub-groq-key");
        registry.add("app.groq.model", () -> "openai/gpt-oss-safeguard-20b");
        registry.add("app.groq.base-url", () -> stubOrigin + "/groq");
        registry.add("app.groq.timeout-ms", () -> "2000");
    }

    private static void handleGemini(HttpExchange exchange) throws IOException {
        geminiCalls.incrementAndGet();
        exchange.getRequestBody().readAllBytes();
        byte[] resp = geminiBody.get().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(geminiStatus.get(), resp.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(resp);
        }
    }

    private static void handleGroq(HttpExchange exchange) throws IOException {
        groqCalls.incrementAndGet();
        exchange.getRequestBody().readAllBytes();
        byte[] resp = groqBody.get().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(groqStatus.get(), resp.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(resp);
        }
    }

    private static String geminiDecision(String decision) {
        String inner = MAPPER.writeValueAsString("{\"decision\":\"" + decision + "\"}");
        return "{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{\"text\":" + inner + "}]}}]}";
    }

    private static String groqDecision(String decision) {
        String inner = MAPPER.writeValueAsString("{\"decision\":\"" + decision + "\"}");
        return "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":" + inner + "}}]}";
    }

    @BeforeEach
    void setUp() {
        cleanDb();
        rateLimiter.reset();
        fallbackModerationService.resetBreakers();
        geminiCalls.set(0);
        groqCalls.set(0);
        geminiStatus.set(200);
        geminiBody.set(geminiDecision("ALLOW"));
        groqStatus.set(200);
        groqBody.set(groqDecision("ALLOW"));

        matchRepository.save(new Match("demo", "India", "Australia"));
        User fan = userRepository.save(new User("fallback-fan@example.com", "hash", "Riya", Role.FAN));
        fanToken = jwtService.generateToken(fan);
    }

    @AfterEach
    void tearDown() {
        cleanDb();
        rateLimiter.reset();
        fallbackModerationService.resetBreakers();
    }

    private void cleanDb() {
        chatMessageRepository.deleteAll();
        predictionRepository.deleteAll();
        auditRepository.deleteAll();
        ballRepository.deleteAll();
        matchRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    void routesGeminiPrimaryAndGroqFallbackEndToEnd() throws Exception {
        // 1. Primary ALLOW -> 201, Groq never called
        mockMvc.perform(post("/api/matches/demo/chat")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"Great bowling!\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.displayName").value("Riya"));
        assertEquals(1, geminiCalls.get());
        assertEquals(0, groqCalls.get());
        assertEquals(1, chatMessageRepository.count());

        // 2. Primary BLOCK -> 422, Groq never called (cannot override valid BLOCK)
        geminiBody.set(geminiDecision("BLOCK"));
        groqBody.set(groqDecision("ALLOW"));
        mockMvc.perform(post("/api/matches/demo/chat")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"abusive message\"}"))
                .andExpect(status().isUnprocessableContent());
        assertEquals(2, geminiCalls.get());
        assertEquals(0, groqCalls.get());
        assertEquals(1, chatMessageRepository.count());

        // 3. Primary 503 UNAVAILABLE + Groq ALLOW -> 201, persisted
        geminiStatus.set(503);
        geminiBody.set("{\"error\":{\"code\":503,\"status\":\"UNAVAILABLE\"}}");
        groqStatus.set(200);
        groqBody.set(groqDecision("ALLOW"));
        mockMvc.perform(post("/api/matches/demo/chat")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"What a six!\"}"))
                .andExpect(status().isCreated());
        assertEquals(3, geminiCalls.get());
        assertEquals(1, groqCalls.get());
        assertEquals(2, chatMessageRepository.count());

        // 4. Primary 503 UNAVAILABLE + Groq BLOCK -> 422, NOT persisted
        groqBody.set(groqDecision("BLOCK"));
        mockMvc.perform(post("/api/matches/demo/chat")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"slur message\"}"))
                .andExpect(status().isUnprocessableContent());
        assertEquals(4, geminiCalls.get());
        assertEquals(2, groqCalls.get());
        assertEquals(2, chatMessageRepository.count());

        // 5. After 2 consecutive Gemini failures (steps 3 & 4), Gemini circuit is OPEN -> skips Gemini!
        // Groq 503 -> 503, fail closed, NOT persisted, zero retries
        groqStatus.set(503);
        groqBody.set("{\"error\":{\"type\":\"service_unavailable\"}}");
        mockMvc.perform(post("/api/matches/demo/chat")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"both down\"}"))
                .andExpect(status().isServiceUnavailable());
        assertEquals(4, geminiCalls.get());
        assertEquals(3, groqCalls.get());
        assertEquals(2, chatMessageRepository.count());
    }
}
