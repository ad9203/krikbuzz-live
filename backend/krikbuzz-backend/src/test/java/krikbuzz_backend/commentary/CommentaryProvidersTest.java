package krikbuzz_backend.commentary;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class CommentaryProvidersTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private HttpServer server;
    private String origin;

    private final AtomicInteger geminiStatus = new AtomicInteger(200);
    private final AtomicReference<String> geminiBody = new AtomicReference<>("");
    private final AtomicInteger geminiCalls = new AtomicInteger(0);
    private final AtomicLong geminiDelayMs = new AtomicLong(0);
    private final AtomicReference<String> capturedGeminiKey = new AtomicReference<>();
    private final AtomicReference<String> capturedGeminiReq = new AtomicReference<>();

    private final AtomicInteger groqStatus = new AtomicInteger(200);
    private final AtomicReference<String> groqBody = new AtomicReference<>("");
    private final AtomicInteger groqCalls = new AtomicInteger(0);
    private final AtomicReference<String> capturedGroqAuth = new AtomicReference<>();
    private final AtomicReference<String> capturedGroqReq = new AtomicReference<>();

    private final CommentaryContext sampleContext = new CommentaryContext(
            "demo", 12L, 1, 1, "India", "Australia",
            1, 11, 4, 0, 4, null, false, true,
            24, 1, "1.5", 13.09
    );

    @BeforeEach
    void setUp() throws IOException {
        geminiStatus.set(200);
        geminiCalls.set(0);
        geminiDelayMs.set(0);
        geminiBody.set(geminiJson("{\"commentary\":\"Four runs! India move to 24/1 after 1.5 overs.\"}"));
        capturedGeminiKey.set(null);
        capturedGeminiReq.set(null);

        groqStatus.set(200);
        groqCalls.set(0);
        groqBody.set(groqJson("{\"commentary\":\"Boundary for four! India reach 24/1.\"}"));
        capturedGroqAuth.set(null);
        capturedGroqReq.set(null);

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/gemini", this::handleGemini);
        server.createContext("/groq", this::handleGroq);
        server.start();
        origin = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private void handleGemini(HttpExchange exchange) throws IOException {
        geminiCalls.incrementAndGet();
        capturedGeminiKey.set(exchange.getRequestHeaders().getFirst("x-goog-api-key"));
        capturedGeminiReq.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        long sleep = geminiDelayMs.get();
        if (sleep > 0) {
            try {
                Thread.sleep(sleep);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        send(exchange, geminiStatus.get(), geminiBody.get());
    }

    private void handleGroq(HttpExchange exchange) throws IOException {
        groqCalls.incrementAndGet();
        capturedGroqAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
        capturedGroqReq.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        send(exchange, groqStatus.get(), groqBody.get());
    }

    private void send(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private String geminiJson(String innerJson) {
        String escaped = objectMapper.writeValueAsString(innerJson);
        return "{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{\"text\":" + escaped + "}]}}]}";
    }

    private String groqJson(String innerJson) {
        String escaped = objectMapper.writeValueAsString(innerJson);
        return "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":" + escaped + "}}]}";
    }

    private GeminiCommentaryProvider gemini(String key, long timeoutMs) {
        return new GeminiCommentaryProvider(objectMapper, key, "gemini-3.5-flash-lite", origin + "/gemini", timeoutMs, "MINIMAL", 128);
    }

    private GroqCommentaryProvider groq(String key, long timeoutMs) {
        return new GroqCommentaryProvider(objectMapper, key, "openai/gpt-oss-20b", origin + "/groq", timeoutMs, "low", 256);
    }

    @Test
    void geminiPrimarySuccessUsesDedicatedPromptAndNeverCallsGroq() {
        FallbackCommentaryService router = new FallbackCommentaryService(gemini("fake-gem-key", 2000), groq("fake-groq-key", 2000), true);

        CommentaryResult result = router.generate(sampleContext);
        assertEquals("gemini", result.provider());
        assertEquals("Four runs! India move to 24/1 after 1.5 overs.", result.commentary());
        assertEquals(1, geminiCalls.get());
        assertEquals(0, groqCalls.get());
        assertEquals("fake-gem-key", capturedGeminiKey.get());

        JsonNode req = objectMapper.readTree(capturedGeminiReq.get());
        String sysPrompt = req.path("systemInstruction").path("parts").get(0).path("text").asString();
        assertTrue(sysPrompt.contains("Never invent player names"));
        assertFalse(sysPrompt.contains("ALLOW"), "Must not reuse moderation prompt");
    }

    @Test
    void geminiFailureFallsBackToGroqGeneralTextModel() {
        geminiStatus.set(503);
        geminiBody.set("{\"error\":{\"code\":503,\"status\":\"UNAVAILABLE\"}}");
        FallbackCommentaryService router = new FallbackCommentaryService(gemini("fake-gem-key", 2000), groq("fake-groq-key", 2000), true);

        CommentaryResult result = router.generate(sampleContext);
        assertEquals("groq", result.provider());
        assertEquals("openai/gpt-oss-20b", result.model());
        assertEquals("Boundary for four! India reach 24/1.", result.commentary());
        assertEquals(1, geminiCalls.get());
        assertEquals(1, groqCalls.get());
        assertEquals("Bearer fake-groq-key", capturedGroqAuth.get());

        JsonNode req = objectMapper.readTree(capturedGroqReq.get());
        assertEquals("openai/gpt-oss-20b", req.path("model").asString());
        assertEquals("json_object", req.path("response_format").path("type").asString());
        assertEquals("low", req.path("reasoning_effort").asString());
        assertFalse(req.has("include_reasoning"));
        assertFalse(req.has("reasoning_format"));
    }

    @Test
    void bothProvidersUnavailableThrowsWithoutRetriesAndNeverLeaksKeys() {
        geminiStatus.set(503);
        groqStatus.set(503);
        FallbackCommentaryService router = new FallbackCommentaryService(
                gemini("secret-gem-123", 2000), groq("secret-groq-456", 2000), true);

        CommentaryGenerationException ex = assertThrows(
                CommentaryGenerationException.class,
                () -> router.generate(sampleContext)
        );
        assertEquals(1, geminiCalls.get());
        assertEquals(1, groqCalls.get());
        assertFalse(String.valueOf(ex.getMessage()).contains("secret-gem-123"));
        assertFalse(String.valueOf(ex.getMessage()).contains("secret-groq-456"));
    }

    @Test
    void sanitizerRejectsEmptyOversizedAndStripsNewlinesAndControlChars() {
        assertEquals(
                "Four runs! India reach 24/1.",
                CommentarySanitizer.sanitizeAndValidate("  \"Four runs!\n\tIndia\u0007 reach  24/1.\"  ")
        );
        assertThrows(CommentaryGenerationException.class, () -> CommentarySanitizer.sanitizeAndValidate("   \n\t "));
        assertThrows(CommentaryGenerationException.class, () -> CommentarySanitizer.sanitizeAndValidate("a".repeat(221)));

        geminiBody.set(geminiJson("{\"commentary\":\"\"}"));
        assertThrows(CommentaryGenerationException.class, () -> gemini("fake-key", 2000).generate(sampleContext));

        geminiBody.set(geminiJson("{\"commentary\":\"" + "x".repeat(230) + "\"}"));
        assertThrows(CommentaryGenerationException.class, () -> gemini("fake-key", 2000).generate(sampleContext));

        geminiBody.set("not-json");
        assertThrows(CommentaryGenerationException.class, () -> gemini("fake-key", 2000).generate(sampleContext));
    }

    @Test
    void groqRejectsInvalidModelIdsWithPathTraversal() {
        assertFalse(GroqCommentaryProvider.isValidModelId("../bad"));
        assertTrue(GroqCommentaryProvider.isValidModelId("openai/gpt-oss-20b"));
    }
}
