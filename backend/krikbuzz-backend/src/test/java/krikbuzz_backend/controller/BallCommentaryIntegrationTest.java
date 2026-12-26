package krikbuzz_backend.controller;

import krikbuzz_backend.commentary.CommentaryContext;
import krikbuzz_backend.commentary.CommentaryProvider;
import krikbuzz_backend.commentary.CommentaryResult;
import krikbuzz_backend.commentary.FallbackCommentaryService;
import krikbuzz_backend.dto.CreateBallRequest;
import krikbuzz_backend.entity.BallCommentary;
import krikbuzz_backend.entity.CommentaryStatus;
import krikbuzz_backend.entity.Match;
import krikbuzz_backend.repository.*;
import krikbuzz_backend.service.BallCommentaryPersistenceService;
import krikbuzz_backend.service.BallCommentaryService;
import krikbuzz_backend.service.BallService;
import krikbuzz_backend.service.CommentaryRecoveryRunner;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class BallCommentaryIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private BallService ballService;

    @Autowired
    private BallCommentaryService commentaryService;

    @Autowired
    private BallCommentaryPersistenceService commentaryPersistenceService;

    @Autowired
    private CommentaryRecoveryRunner recoveryRunner;

    @Autowired
    private BallCommentaryRepository commentaryRepository;

    @Autowired
    private BallRepository ballRepository;

    @Autowired
    private MatchRepository matchRepository;

    @Autowired
    private PredictionRepository predictionRepository;

    @Autowired
    private ChatMessageRepository chatMessageRepository;

    @Autowired
    private RoleChangeAuditRepository auditRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    @Qualifier("geminiCommentaryProvider")
    private CommentaryProvider geminiProvider;

    @MockitoBean
    @Qualifier("groqCommentaryProvider")
    private CommentaryProvider groqProvider;

    @DynamicPropertySource
    static void enableCommentary(DynamicPropertyRegistry registry) {
        registry.add("app.commentary.enabled", () -> "true");
        registry.add("app.commentary.fallback-enabled", () -> "true");
        registry.add("app.commentary.recovery-enabled", () -> "false");
        registry.add("app.commentary.min-interval-ms", () -> "0");
        registry.add("app.commentary.stale-lease-seconds", () -> "10");
        registry.add("app.commentary.max-attempts", () -> "2");
    }

    @BeforeEach
    void setUp() {
        cleanDb();
        reset(geminiProvider, groqProvider);
        when(geminiProvider.providerName()).thenReturn("gemini");
        when(geminiProvider.isConfigured()).thenReturn(true);
        when(groqProvider.providerName()).thenReturn("groq");
        when(groqProvider.isConfigured()).thenReturn(true);
        matchRepository.save(new Match("demo", "India", "Australia"));
    }

    @AfterEach
    void tearDown() {
        cleanDb();
    }

    private void cleanDb() {
        commentaryRepository.deleteAll();
        chatMessageRepository.deleteAll();
        predictionRepository.deleteAll();
        auditRepository.deleteAll();
        ballRepository.deleteAll();
        matchRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    void ballPersistsAndBroadcastsBeforeDelayedAiCommentaryCompletesThenOverlaysRestHistory() throws Exception {
        CountDownLatch aiStarted = new CountDownLatch(1);
        CountDownLatch releaseAi = new CountDownLatch(1);

        when(geminiProvider.generate(any(CommentaryContext.class))).thenAnswer(inv -> {
            aiStarted.countDown();
            releaseAi.await(5, TimeUnit.SECONDS);
            return new CommentaryResult("Four runs! India move to 4/0 after 0.1 overs.", "gemini", "stub-model");
        });

        TestWsClient ws = connectWs();
        try {
            var created = ballService.createBall("demo", new CreateBallRequest(1, 0, 4, 0, false, true, null, "Static four."));
            assertEquals(1L, created.seq());

            // type:"ball" MUST arrive while AI provider is still blocked!
            assertTrue(ws.awaitType("ball", 1, 5, TimeUnit.SECONDS));
            assertTrue(aiStarted.await(5, TimeUnit.SECONDS));
            assertEquals(0, ws.commentaryEvents.size());
            assertEquals("Static four.", ws.ballEvents.get(0).get("commentary").asString());

            // Release AI -> type:"commentary" arrives asynchronously
            releaseAi.countDown();
            assertTrue(ws.awaitType("commentary", 1, 5, TimeUnit.SECONDS));

            JsonNode commentaryEvt = ws.commentaryEvents.get(0);
            assertEquals("commentary", commentaryEvt.get("type").asString());
            assertEquals("demo", commentaryEvt.get("matchId").asString());
            assertEquals(1L, commentaryEvt.get("seq").asLong());
            assertEquals("ai", commentaryEvt.get("source").asString());
            assertEquals("Four runs! India move to 4/0 after 0.1 overs.", commentaryEvt.get("commentary").asString());

            // REST history overlays completed AI commentary without changing response shape
            mockMvc.perform(get("/api/matches/demo/balls?since=0"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.balls[0].seq").value(1))
                    .andExpect(jsonPath("$.balls[0].commentary").value("Four runs! India move to 4/0 after 0.1 overs."));

            // Replay snapshot also overlays completed AI commentary
            var snapshot = ballService.getReplaySnapshot("demo", 0L);
            assertEquals("Four runs! India move to 4/0 after 0.1 overs.", snapshot.events().get(0).commentary());

            // Original immutable Ball.commentary stays intact as static fallback
            assertEquals("Static four.", ballRepository.findByMatchIdAndSeqGreaterThanOrderBySeqAsc("demo", 0L).get(0).getCommentary());
        } finally {
            releaseAi.countDown();
            ws.close();
        }
    }

    @Test
    void rolledBackBallTransactionNeverTriggersCommentary() throws Exception {
        assertThrows(RuntimeException.class, () -> transactionTemplate.execute(status -> {
            ballService.createBall("demo", new CreateBallRequest(1, 0, 6, 0, false, true, null, "SIX"));
            throw new RuntimeException("Simulated rollback");
        }));

        Thread.sleep(200);
        verify(geminiProvider, never()).generate(any());
        assertEquals(0, commentaryRepository.count());
    }

    @Test
    void concurrentDuplicateEventsCreateOneRowAndCallProviderOnce() throws Exception {
        AtomicInteger calls = new AtomicInteger(0);
        when(geminiProvider.generate(any())).thenAnswer(inv -> {
            calls.incrementAndGet();
            Thread.sleep(80);
            return new CommentaryResult("Dot ball. Score stays 0/0.", "gemini", "stub-model");
        });

        CommentaryContext ctx = new CommentaryContext(
                "demo", 55L, 1, 1, "India", "Australia",
                0, 1, 0, 0, 0, null, false, true,
                0, 0, "0.1", 0.0
        );

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        commentaryService.process(ctx);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            for (Future<?> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, calls.get());
        assertEquals(1, commentaryRepository.count());
        BallCommentary saved = commentaryRepository.findByMatchIdAndSeq("demo", 55L).orElseThrow();
        assertEquals(CommentaryStatus.COMPLETED, saved.getStatus());
        assertEquals(1, saved.getAttempts());
    }

    @Test
    void queueOverflowDiscardsExcessTasksWithoutBlockingCaller() throws Exception {
        CountDownLatch blockWorker = new CountDownLatch(1);
        CommentaryProvider slowProvider = mock(CommentaryProvider.class);
        when(slowProvider.providerName()).thenReturn("gemini");
        when(slowProvider.isConfigured()).thenReturn(true);
        when(slowProvider.generate(any())).thenAnswer(inv -> {
            blockWorker.await(5, TimeUnit.SECONDS);
            return new CommentaryResult("Done.", "gemini", "stub");
        });
        CommentaryProvider unusedGroq = mock(CommentaryProvider.class);
        when(unusedGroq.providerName()).thenReturn("groq");
        when(unusedGroq.isConfigured()).thenReturn(false);

        BallCommentaryService smallPool = new BallCommentaryService(
                commentaryPersistenceService,
                new FallbackCommentaryService(slowProvider, unusedGroq, false),
                true, 0L, 30L, 2,
                1, 1, 1
        );

        try {
            long startMs = System.currentTimeMillis();
            for (int i = 1; i <= 10; i++) {
                smallPool.submitAsync(new CommentaryContext(
                        "demo", (long) i, 1, 1, "India", "Australia",
                        0, i, 1, 0, 1, null, false, true, i, 0, "0.1", 6.0
                ));
            }
            long elapsedMs = System.currentTimeMillis() - startMs;
            assertTrue(elapsedMs < 1000, "Overflow must discard immediately without blocking caller, took " + elapsedMs + " ms");
        } finally {
            blockWorker.countDown();
            smallPool.shutdown();
        }
    }

    @Test
    void stalePendingRecoveryReclaimsExpiredLeaseAndNeverRegeneratesCompleted() throws Exception {
        when(geminiProvider.generate(any()))
                .thenReturn(new CommentaryResult("Recovered line.", "gemini", "stub-model"));

        // Create two balls directly (no live event needed)
        ballService.createBall("demo", new CreateBallRequest(1, 0, 1, 0, false, true, null, "Static 1"));
        Thread.sleep(150);
        reset(geminiProvider);
        when(geminiProvider.providerName()).thenReturn("gemini");
        when(geminiProvider.isConfigured()).thenReturn(true);
        when(geminiProvider.generate(any()))
                .thenReturn(new CommentaryResult("Recovered line.", "gemini", "stub-model"));

        // Mark seq=1 as COMPLETED and seq=2 as stale PENDING
        BallCommentary row1 = commentaryRepository.findByMatchIdAndSeq("demo", 1L).orElseGet(() ->
                commentaryRepository.save(new BallCommentary("demo", 1L, 1, 1, 0, LocalDateTime.now().minusMinutes(5))));
        row1.setStatus(CommentaryStatus.COMPLETED);
        row1.setCommentary("Original completed line.");
        commentaryRepository.saveAndFlush(row1);

        // Save ball seq=2 directly via repository with stale PENDING claim
        var ball2 = new krikbuzz_backend.entity.Ball();
        ball2.setMatchId("demo");
        ball2.setSeq(2L);
        ball2.setCycle(1);
        ball2.setInnings(1);
        ball2.setOverNumber(0);
        ball2.setBatterRuns(2);
        ball2.setExtraRuns(0);
        ball2.setTotalRuns(2);
        ball2.setWicket(false);
        ball2.setLegalDelivery(true);
        ball2.setCommentary("Static 2");
        ballRepository.saveAndFlush(ball2);

        BallCommentary stale = new BallCommentary("demo", 2L, 1, 1, 0, LocalDateTime.now().minusMinutes(5));
        commentaryRepository.saveAndFlush(stale);

        int submitted = recoveryRunner.recoverRecentMissingCommentary("demo", 10);
        assertEquals(1, submitted, "Only stale seq=2 should be submitted; COMPLETED seq=1 must be skipped");

        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            BallCommentary check = commentaryRepository.findByMatchIdAndSeq("demo", 2L).orElseThrow();
            if (check.getStatus() == CommentaryStatus.COMPLETED) break;
            Thread.sleep(25);
        }

        BallCommentary recovered = commentaryRepository.findByMatchIdAndSeq("demo", 2L).orElseThrow();
        assertEquals(CommentaryStatus.COMPLETED, recovered.getStatus());
        assertEquals("Recovered line.", recovered.getCommentary());
        assertEquals(2, recovered.getAttempts());
        verify(geminiProvider, times(1)).generate(any());
    }

    private TestWsClient connectWs() throws Exception {
        TestWsClient client = new TestWsClient(objectMapper);
        client.ws = HttpClient.newHttpClient().newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + port + "/ws?matchId=demo&since=0"), client)
                .get(5, TimeUnit.SECONDS);
        assertTrue(client.opened.await(5, TimeUnit.SECONDS));
        Thread.sleep(60);
        return client;
    }

    static class TestWsClient implements WebSocket.Listener {
        private final ObjectMapper mapper;
        private final StringBuilder partial = new StringBuilder();
        final CountDownLatch opened = new CountDownLatch(1);
        final List<JsonNode> ballEvents = Collections.synchronizedList(new ArrayList<>());
        final List<JsonNode> commentaryEvents = Collections.synchronizedList(new ArrayList<>());
        volatile WebSocket ws;

        TestWsClient(ObjectMapper mapper) {
            this.mapper = mapper;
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
                JsonNode node = mapper.readTree(partial.toString());
                partial.setLength(0);
                String type = node.path("type").asString();
                if ("ball".equals(type)) ballEvents.add(node);
                if ("commentary".equals(type)) commentaryEvents.add(node);
            }
            webSocket.request(1);
            return CompletableFuture.completedFuture(null);
        }

        boolean awaitType(String type, int expected, long timeout, TimeUnit unit) throws InterruptedException {
            List<JsonNode> list = "ball".equals(type) ? ballEvents : commentaryEvents;
            long deadline = System.nanoTime() + unit.toNanos(timeout);
            while (list.size() < expected && System.nanoTime() < deadline) {
                Thread.sleep(15);
            }
            return list.size() >= expected;
        }

        void close() {
            if (ws != null) ws.abort();
        }
    }
}
