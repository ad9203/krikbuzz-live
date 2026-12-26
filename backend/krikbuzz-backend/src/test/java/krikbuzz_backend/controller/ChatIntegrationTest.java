package krikbuzz_backend.controller;

import krikbuzz_backend.dto.CreateBallRequest;
import krikbuzz_backend.entity.Match;
import krikbuzz_backend.entity.Role;
import krikbuzz_backend.entity.User;
import krikbuzz_backend.moderation.ChatModerationService;
import krikbuzz_backend.moderation.ModerationResult;
import krikbuzz_backend.moderation.ModerationUnavailableException;
import krikbuzz_backend.repository.*;
import krikbuzz_backend.security.JwtService;
import krikbuzz_backend.service.BallService;
import krikbuzz_backend.service.ChatRateLimiter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.net.http.WebSocket;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(ChatIntegrationTest.TestRateLimitConfig.class)
class ChatIntegrationTest {

    private static final Instant BASE_TIME = Instant.parse("2026-12-24T12:00:00Z");

    @TestConfiguration
    static class TestRateLimitConfig {
        @Bean
        MutableClock testChatClock() {
            return new MutableClock(BASE_TIME);
        }

        @Bean
        @Primary
        ChatRateLimiter testChatRateLimiter(MutableClock testChatClock) {
            return new ChatRateLimiter(5, Duration.ofSeconds(10), testChatClock);
        }
    }

    static class MutableClock extends Clock {
        private volatile Instant instant;

        MutableClock(Instant instant) {
            this.instant = instant;
        }

        void set(Instant instant) {
            this.instant = instant;
        }

        void advance(Duration duration) {
            this.instant = this.instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    @LocalServerPort
    private int port;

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
    private MatchCycleResultRepository resultRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ChatRateLimiter rateLimiter;

    @Autowired
    private MutableClock testChatClock;

    @Autowired
    private BallService ballService;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private ChatModerationService moderationService;

    private String fanToken;
    private String adminToken;

    @BeforeEach
    void setUp() {
        cleanDb();
        testChatClock.set(BASE_TIME);
        rateLimiter.reset();
        reset(moderationService);
        when(moderationService.moderate(anyString())).thenReturn(ModerationResult.allow());

        matchRepository.save(new Match("demo", "India", "Australia"));
        User fan = userRepository.save(new User("chat-fan@example.com", "hash", "Asha", Role.FAN));
        User admin = userRepository.save(new User("chat-admin@example.com", "hash", "Admin", Role.ADMIN));
        fanToken = jwtService.generateToken(fan);
        adminToken = jwtService.generateToken(admin);
    }

    @AfterEach
    void tearDown() {
        cleanDb();
        rateLimiter.reset();
    }

    private void cleanDb() {
        resultRepository.deleteAll();
        chatMessageRepository.deleteAll();
        predictionRepository.deleteAll();
        auditRepository.deleteAll();
        ballRepository.deleteAll();
        matchRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    void enforcesAuthValidationBlocked422Unavailable503AndBroadcastsAcceptedToTwoClients() throws Exception {
        // Anonymous -> 401
        mockMvc.perform(post("/api/matches/demo/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"Hello!\"}"))
                .andExpect(status().isUnauthorized());

        // ADMIN cannot post as FAN -> 403
        mockMvc.perform(post("/api/matches/demo/chat")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"Hello!\"}"))
                .andExpect(status().isForbidden());

        // Blank text -> 400
        mockMvc.perform(post("/api/matches/demo/chat")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"   \"}"))
                .andExpect(status().isBadRequest());

        // Missing match -> 404
        mockMvc.perform(post("/api/matches/missing/chat")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"Hi\"}"))
                .andExpect(status().isNotFound());

        // Connect two live WebSocket clients
        ChatWsClient c1 = connectWs();
        ChatWsClient c2 = connectWs();
        try {
            // 1. Abusive message -> 422, neither stored nor broadcast
            when(moderationService.moderate("bad message"))
                    .thenReturn(ModerationResult.block("Abusive language detected"));
            mockMvc.perform(post("/api/matches/demo/chat")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"text\":\"bad message\"}"))
                    .andExpect(status().isUnprocessableContent());
            Thread.sleep(150);
            assertEquals(0, chatMessageRepository.count());
            assertTrue(c1.chatMessages.isEmpty());
            assertTrue(c2.chatMessages.isEmpty());

            // 2. Provider outage / timeout / quota -> 503, neither stored nor broadcast
            when(moderationService.moderate("outage message"))
                    .thenThrow(new ModerationUnavailableException("Moderation service unavailable"));
            mockMvc.perform(post("/api/matches/demo/chat")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"text\":\"outage message\"}"))
                    .andExpect(status().isServiceUnavailable());
            Thread.sleep(150);
            assertEquals(0, chatMessageRepository.count());
            assertTrue(c1.chatMessages.isEmpty());
            assertTrue(c2.chatMessages.isEmpty());

            // 3. Accepted message -> 201, NO userId exposed, broadcast to BOTH WS clients
            when(moderationService.moderate("What a shot!"))
                    .thenReturn(ModerationResult.allow());
            mockMvc.perform(post("/api/matches/demo/chat")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"text\":\"What a shot!\"}"))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.displayName").value("Asha"))
                    .andExpect(jsonPath("$.text").value("What a shot!"))
                    .andExpect(jsonPath("$.userId").doesNotExist());

            assertTrue(c1.awaitChat(1, 5, TimeUnit.SECONDS));
            assertTrue(c2.awaitChat(1, 5, TimeUnit.SECONDS));

            JsonNode wsMsg1 = c1.chatMessages.get(0);
            assertEquals("chat", wsMsg1.get("type").asString());
            assertEquals("Asha", wsMsg1.get("displayName").asString());
            assertEquals("What a shot!", wsMsg1.get("text").asString());
            assertFalse(wsMsg1.has("userId"), "Public chat WS event must not expose userId");

            assertEquals("What a shot!", c2.chatMessages.get(0).get("text").asString());

            // Public GET chat history returns safe fields only (no userId)
            mockMvc.perform(get("/api/matches/demo/chat"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].displayName").value("Asha"))
                    .andExpect(jsonPath("$[0].text").value("What a shot!"))
                    .andExpect(jsonPath("$[0].userId").doesNotExist());

            // Ball seq allocation remains unaffected (first ball still gets seq=1)
            assertEquals(1L, ballService.createBall(
                    "demo", new CreateBallRequest(1, 0, 4, 0, false, true, null, "FOUR")).seq());
        } finally {
            c1.close();
            c2.close();
        }
    }

    @Test
    void enforcesRateLimitBeforeCallingModeration() throws Exception {
        for (int i = 1; i <= 5; i++) {
            mockMvc.perform(post("/api/matches/demo/chat")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"text\":\"Cheer " + i + "\"}"))
                    .andExpect(status().isCreated());
            testChatClock.advance(Duration.ofSeconds(1));
        }

        // 6th message within the 10s rolling window is rejected with 429 WITHOUT invoking moderation a 6th time
        mockMvc.perform(post("/api/matches/demo/chat")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"Cheer 6\"}"))
                .andExpect(status().isTooManyRequests());

        verify(moderationService, times(5)).moderate(anyString());
        assertEquals(5, chatMessageRepository.count());

        // Advance beyond the 10-second rolling window from the earliest message -> request passes limiter again
        testChatClock.advance(Duration.ofSeconds(6)); // total elapsed = 11s from t=0
        mockMvc.perform(post("/api/matches/demo/chat")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"Cheer after window\"}"))
                .andExpect(status().isCreated());

        verify(moderationService, times(6)).moderate(anyString());
        assertEquals(6, chatMessageRepository.count());
    }

    @Test
    void geminiTimeoutStillConsumesRateLimitSlot() throws Exception {
        // 1st request times out at Gemini -> 503, not persisted, but MUST still consume a rate-limit slot
        when(moderationService.moderate("timeout message"))
                .thenThrow(new ModerationUnavailableException(
                        "Chat moderation service timed out",
                        new HttpTimeoutException("timed out")));

        mockMvc.perform(post("/api/matches/demo/chat")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"timeout message\"}"))
                .andExpect(status().isServiceUnavailable());

        // Next 4 requests within the same 10s window pass limiter and succeed
        for (int i = 2; i <= 5; i++) {
            mockMvc.perform(post("/api/matches/demo/chat")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"text\":\"Cheer " + i + "\"}"))
                    .andExpect(status().isCreated());
        }

        // 6th request immediately MUST return 429 and MUST NOT call Gemini again
        mockMvc.perform(post("/api/matches/demo/chat")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"Cheer 6 blocked\"}"))
                .andExpect(status().isTooManyRequests());

        verify(moderationService, times(5)).moderate(anyString());
        assertEquals(4, chatMessageRepository.count());

        // After advancing beyond the 10-second window, another request passes the limiter
        testChatClock.advance(Duration.ofSeconds(11));
        mockMvc.perform(post("/api/matches/demo/chat")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"Cheer after timeout window\"}"))
                .andExpect(status().isCreated());

        verify(moderationService, times(6)).moderate(anyString());
        assertEquals(5, chatMessageRepository.count());
    }

    @Test
    void sixConcurrentRequestsWithGemini503ReturnFive503sAndOne429() throws Exception {
        when(moderationService.moderate(anyString()))
                .thenAnswer(invocation -> {
                    // Brief pause so all 6 requests overlap inside the 10s window
                    Thread.sleep(50);
                    throw new ModerationUnavailableException("Chat moderation service is unavailable");
                });

        int requestCount = 6;
        ExecutorService pool = Executors.newFixedThreadPool(requestCount);
        CountDownLatch ready = new CountDownLatch(requestCount);
        CountDownLatch start = new CountDownLatch(1);
        List<Integer> statuses = Collections.synchronizedList(new ArrayList<>());
        List<Future<?>> futures = new ArrayList<>();

        try {
            for (int i = 1; i <= requestCount; i++) {
                final int index = i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        int status = mockMvc.perform(post("/api/matches/demo/chat")
                                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content("{\"text\":\"Concurrent " + index + "\"}"))
                                .andReturn()
                                .getResponse()
                                .getStatus();
                        statuses.add(status);
                    } catch (Exception ex) {
                        throw new RuntimeException(ex);
                    }
                }));
            }

            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            for (Future<?> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        long count503 = statuses.stream().filter(s -> s == 503).count();
        long count429 = statuses.stream().filter(s -> s == 429).count();

        System.out.println("CONCURRENT_6_STATUSES=" + statuses);
        assertEquals(6, statuses.size());
        assertEquals(5, count503, "Expected exactly 5 requests to reach moderation and return 503, got: " + statuses);
        assertEquals(1, count429, "Expected exactly 1 request to be rate-limited with 429, got: " + statuses);
        verify(moderationService, times(5)).moderate(anyString());
        assertEquals(0, chatMessageRepository.count());
    }

    @Test
    void chatIsScopedToCyclePreservesHistoryAndRejectsCompletedCycleSubmissions() throws Exception {
        ChatWsClient client = connectWs();
        try {
            // 1. Message in cycle 1 -> 201 with cycle=1
            mockMvc.perform(post("/api/matches/demo/chat")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"text\":\"Cycle 1 cheer!\"}"))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.cycle").value(1))
                    .andExpect(jsonPath("$.userId").doesNotExist());

            assertTrue(client.awaitChat(1, 5, TimeUnit.SECONDS));
            assertEquals(1, client.chatMessages.get(0).get("cycle").asInt());

            // 2. Complete cycle 1 (innings 1: 3 runs all out -> innings 2: 4 runs wins)
            ballService.createBall("demo", new CreateBallRequest(1, 0, 3, 0, false, true, null, "3"));
            for (int i = 0; i < 10; i++) {
                ballService.createBall("demo", new CreateBallRequest(1, (1 + i) / 6, 0, 0, true, true, null, "W"));
            }
            ballService.createBall("demo", new CreateBallRequest(2, 0, 4, 0, false, true, null, "Win"));

            // 3. Submitting chat to completed cycle 1 returns 409 WITHOUT calling moderation
            reset(moderationService);
            when(moderationService.moderate(anyString())).thenReturn(ModerationResult.allow());
            mockMvc.perform(post("/api/matches/demo/chat")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"text\":\"Too late\"}"))
                    .andExpect(status().isConflict());
            verify(moderationService, never()).moderate(anyString());

            // 4. Roll over to cycle 2 -> GET chat returns [] while cycle-1 message remains in DB
            ballService.createSimulatedBall(
                    "demo", 20, s -> new CreateBallRequest(s.innings(), s.overNumber(), 1, 0, false, true, null, "C2")
            );
            mockMvc.perform(get("/api/matches/demo/chat"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(0));
            assertEquals(1, chatMessageRepository.count());
            assertEquals(1, chatMessageRepository.findAll().get(0).getCycle());

            // 5. Post in cycle 2 -> 201 with cycle=2; GET returns only cycle-2 message
            mockMvc.perform(post("/api/matches/demo/chat")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"text\":\"Cycle 2 cheer!\"}"))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.cycle").value(2));

            mockMvc.perform(get("/api/matches/demo/chat"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(1))
                    .andExpect(jsonPath("$[0].cycle").value(2))
                    .andExpect(jsonPath("$[0].text").value("Cycle 2 cheer!"));
            assertEquals(2, chatMessageRepository.count());
        } finally {
            client.close();
        }
    }

    private ChatWsClient connectWs() throws Exception {
        ChatWsClient client = new ChatWsClient(objectMapper);
        WebSocket ws = HttpClient.newHttpClient().newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + port + "/ws?matchId=demo&since=0"), client)
                .get(5, TimeUnit.SECONDS);
        client.ws = ws;
        assertTrue(client.opened.await(5, TimeUnit.SECONDS));
        // Small pause to ensure replay -> LIVE transition completes
        Thread.sleep(60);
        return client;
    }

    static class ChatWsClient implements WebSocket.Listener {
        private final ObjectMapper objectMapper;
        private final StringBuilder partial = new StringBuilder();
        final CountDownLatch opened = new CountDownLatch(1);
        final List<JsonNode> chatMessages = Collections.synchronizedList(new ArrayList<>());
        volatile WebSocket ws;

        ChatWsClient(ObjectMapper objectMapper) {
            this.objectMapper = objectMapper;
        }

        @Override
        public void onOpen(WebSocket webSocket) {
            opened.countDown();
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            partial.append(data);
            if (last) {
                JsonNode node = objectMapper.readTree(partial.toString());
                partial.setLength(0);
                if ("chat".equals(node.path("type").asString())) {
                    chatMessages.add(node);
                }
            }
            webSocket.request(1);
            return CompletableFuture.completedFuture(null);
        }

        boolean awaitChat(int expected, long timeout, TimeUnit unit) throws InterruptedException {
            long deadline = System.nanoTime() + unit.toNanos(timeout);
            while (chatMessages.size() < expected && System.nanoTime() < deadline) {
                Thread.sleep(15);
            }
            return chatMessages.size() >= expected;
        }

        void close() {
            if (ws != null) {
                ws.abort();
            }
        }
    }
}
