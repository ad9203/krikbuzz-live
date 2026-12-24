package krikbuzz_backend.realtime;

import krikbuzz_backend.dto.CreateBallRequest;
import krikbuzz_backend.entity.Match;
import krikbuzz_backend.repository.BallRepository;
import krikbuzz_backend.repository.MatchRepository;
import krikbuzz_backend.service.BallService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class WebSocketReplayIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private MatchRepository matchRepository;

    @Autowired
    private BallRepository ballRepository;

    @Autowired
    private BallService ballService;

    @Autowired
    private BallWebSocketHub hub;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    @BeforeEach
    void setUp() {
        ballRepository.deleteAll();
        matchRepository.deleteAll();
        matchRepository.save(new Match("demo", "India", "Australia"));
    }

    @Test
    void replaysSinceAndStreamsLiveAfterCommitNeverSendingRolledBackEvents() throws Exception {
        for (int i = 0; i < 4; i++) {
            ballService.createBall("demo", new CreateBallRequest(1, 0, 1, 0, false, true, null, "Ball " + (i + 1)));
        }

        TestWsClient client = connect("demo", 0);
        try {
            assertTrue(client.awaitCount(4, 5, TimeUnit.SECONDS));
            assertEquals(List.of(1L, 2L, 3L, 4L), client.receivedSeqs());

            JsonNode first = client.messages.get(0);
            assertEquals("ball", first.get("type").asString());
            assertEquals("demo", first.get("matchId").asString());
            assertEquals(1, first.get("cycle").asInt());
            assertEquals(1, first.get("innings").asInt());
            assertEquals(0, first.get("overNumber").asInt());
            assertEquals(1, first.get("totalRuns").asInt());
            assertTrue(first.get("legalDelivery").asBoolean());

            // Rolled-back ball must NEVER be broadcast
            assertThrows(RuntimeException.class, () ->
                    transactionTemplate.execute(status -> {
                        ballService.createBall("demo", new CreateBallRequest(1, 0, 6, 0, false, true, null, "ROLLED BACK"));
                        throw new RuntimeException("Rollback!");
                    })
            );
            Thread.sleep(200);
            assertEquals(4, client.messages.size(), "Rolled-back ball must never reach WebSocket clients");

            // Committed live ball arrives with scoreboard snapshot
            ballService.createBall("demo", new CreateBallRequest(1, 0, 4, 0, false, true, null, "LIVE FOUR"));
            assertTrue(client.awaitCount(5, 5, TimeUnit.SECONDS));
            JsonNode fifth = client.messages.get(4);
            assertEquals(5L, fifth.get("seq").asLong());
            assertEquals(8, fifth.get("scoreboard").get("totalRuns").asInt());
            assertEquals(5, fifth.get("scoreboard").get("legalBalls").asInt());
            assertEquals("0.5", fifth.get("scoreboard").get("overs").asString());
        } finally {
            client.close();
        }
    }

    @Test
    void handlesRepeatedReconnectsAndConcurrentReplayLiveRace() throws Exception {
        for (int i = 0; i < 3; i++) {
            ballService.createBall("demo", new CreateBallRequest(1, 0, 1, 0, false, true, null, "Initial " + (i + 1)));
        }

        // First session catches up 1..3 and disconnects
        TestWsClient first = connect("demo", 0);
        assertTrue(first.awaitCount(3, 5, TimeUnit.SECONDS));
        assertEquals(List.of(1L, 2L, 3L), first.receivedSeqs());
        first.close();

        // Balls 4..6 arrive while disconnected
        for (int i = 0; i < 3; i++) {
            ballService.createBall("demo", new CreateBallRequest(1, 0, 1, 0, false, true, null, "Missed " + (i + 4)));
        }

        // Start publishing live wide deliveries 7..16 concurrently while reconnecting with since=3
        ExecutorService writer = Executors.newSingleThreadExecutor();
        Future<?> burst = writer.submit(() -> {
            for (int i = 0; i < 10; i++) {
                ballService.createBall("demo", new CreateBallRequest(1, 1, 0, 1, false, false, "WIDE", "Burst " + (i + 7)));
            }
        });

        TestWsClient reconnected = connect("demo", 3);
        try {
            burst.get(10, TimeUnit.SECONDS);
            assertTrue(reconnected.awaitCount(13, 5, TimeUnit.SECONDS));
            List<Long> expected = new ArrayList<>();
            for (long s = 4; s <= 16; s++) {
                expected.add(s);
            }
            assertEquals(expected, reconnected.receivedSeqs());
        } finally {
            reconnected.close();
            writer.shutdownNow();
        }
    }

    @Test
    void anonymousHandshakeSucceedsEvenWithOriginOrInvalidBearerWhileRestStaysProtected() throws Exception {
        ballService.createBall("demo", new CreateBallRequest(1, 0, 1, 0, false, true, null, "Public ball"));

        // 1. Anonymous WS handshake with browser Origin header succeeds
        TestWsClient anonClient = new TestWsClient(objectMapper, null);
        WebSocket anonWs = httpClient.newWebSocketBuilder()
                .header("Origin", "http://localhost:5173")
                .buildAsync(URI.create("ws://localhost:" + port + "/ws?matchId=demo&since=0"), anonClient)
                .get(5, TimeUnit.SECONDS);
        anonClient.ws = anonWs;
        try {
            assertTrue(anonClient.awaitCount(1, 5, TimeUnit.SECONDS));
            assertEquals(List.of(1L), anonClient.receivedSeqs());
        } finally {
            anonClient.close();
        }

        // 2. WS handshake with an invalid Bearer header is skipped by JwtAuthenticationFilter and succeeds
        TestWsClient badAuthWsClient = new TestWsClient(objectMapper, null);
        WebSocket badAuthWs = httpClient.newWebSocketBuilder()
                .header("Authorization", "Bearer invalid.stale.token")
                .buildAsync(URI.create("ws://localhost:" + port + "/ws?matchId=demo&since=0"), badAuthWsClient)
                .get(5, TimeUnit.SECONDS);
        badAuthWsClient.ws = badAuthWs;
        try {
            assertTrue(badAuthWsClient.awaitCount(1, 5, TimeUnit.SECONDS));
            assertEquals(List.of(1L), badAuthWsClient.receivedSeqs());
        } finally {
            badAuthWsClient.close();
        }

        // 3. Protected REST endpoints still require JWT (401 Unauthorized)
        assertRestStatus("GET", "/api/auth/me", 401);
        assertRestStatus("GET", "/api/admin/users", 401);
        assertRestStatus("POST", "/api/matches/demo/simulate", 401);
        assertRestStatus("POST", "/api/matches/demo/balls", 401);
    }

    @Test
    void rejectsInvalidQueryParamsAndUnknownMatch() throws Exception {
        assertClosesWithPolicy("/ws?matchId=missing&since=0");
        assertClosesWithPolicy("/ws?matchId=demo&since=-1");
        assertClosesWithPolicy("/ws?matchId=demo&since=abc");
        assertClosesWithPolicy("/ws?since=0");
    }

    @Test
    void broadcastsToFiftyClientsWithinOneSecondAndReportsLatency() throws Exception {
        int clientCount = 50;
        int ballCount = 20;

        List<TestWsClient> clients = new ArrayList<>(clientCount);
        Map<Long, Long> publishNanos = new ConcurrentHashMap<>();
        List<Double> latenciesMs = Collections.synchronizedList(new ArrayList<>(clientCount * ballCount));

        try {
            for (int i = 0; i < clientCount; i++) {
                TestWsClient c = connect("demo", 0, (seq, recvNanos) -> {
                    Long sent = publishNanos.get(seq);
                    if (sent != null) {
                        latenciesMs.add((recvNanos - sent) / 1_000_000.0);
                    }
                });
                clients.add(c);
            }

            // Wait until all 50 sessions are registered and ready
            long readyDeadline = System.currentTimeMillis() + 5000;
            while (hub.activeConnectionCount("demo") < clientCount && System.currentTimeMillis() < readyDeadline) {
                Thread.sleep(20);
            }
            assertEquals(clientCount, hub.activeConnectionCount("demo"), "All 50 clients must be connected");

            for (int i = 1; i <= ballCount; i++) {
                long seq = i;
                publishNanos.put(seq, System.nanoTime());
                ballService.createBall("demo", new CreateBallRequest(1, 0, 0, 1, false, false, "WIDE", "Load ball " + seq));
                // Small pacing so each broadcast wave is measured cleanly
                Thread.sleep(25);
            }

            for (int i = 0; i < clientCount; i++) {
                TestWsClient c = clients.get(i);
                assertTrue(c.awaitCount(ballCount, 5, TimeUnit.SECONDS),
                        "Client " + i + " only received " + c.messages.size() + " of " + ballCount);
                List<Long> expected = new ArrayList<>();
                for (long s = 1; s <= ballCount; s++) {
                    expected.add(s);
                }
                assertEquals(expected, c.receivedSeqs(), "Client " + i + " sequence mismatch");
            }

            assertEquals(clientCount * ballCount, latenciesMs.size());
            List<Double> sorted = new ArrayList<>(latenciesMs);
            Collections.sort(sorted);
            double min = sorted.get(0);
            double p50 = percentile(sorted, 50);
            double p95 = percentile(sorted, 95);
            double max = sorted.get(sorted.size() - 1);

            System.out.printf("50-CLIENT WS LATENCY (%d deliveries): min=%.2f ms, p50=%.2f ms, p95=%.2f ms, max=%.2f ms%n",
                    sorted.size(), min, p50, p95, max);

            assertTrue(max < 1000.0, "Expected max delivery latency < 1000 ms, got " + max + " ms");
        } finally {
            for (TestWsClient c : clients) {
                c.close();
            }
        }
    }

    private void assertRestStatus(String method, String path, int expectedStatus) throws Exception {
        var builder = java.net.http.HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        if ("POST".equals(method)) {
            builder.header("Content-Type", "application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString("{}"));
        } else {
            builder.GET();
        }
        var response = httpClient.send(builder.build(), java.net.http.HttpResponse.BodyHandlers.ofString());
        assertEquals(expectedStatus, response.statusCode(), method + " " + path + " should return " + expectedStatus);
    }

    private void assertClosesWithPolicy(String pathAndQuery) throws Exception {
        CountDownLatch closed = new CountDownLatch(1);
        AtomicInteger closeCode = new AtomicInteger(-1);
        WebSocket ws = httpClient.newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + port + pathAndQuery), new WebSocket.Listener() {
                    @Override
                    public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
                        closeCode.set(statusCode);
                        closed.countDown();
                        return CompletableFuture.completedFuture(null);
                    }
                }).get(5, TimeUnit.SECONDS);
        assertTrue(closed.await(5, TimeUnit.SECONDS), "Expected server to close " + pathAndQuery);
        assertEquals(1008, closeCode.get());
        ws.abort();
    }

    private TestWsClient connect(String matchId, long since) throws Exception {
        return connect(matchId, since, null);
    }

    private TestWsClient connect(String matchId, long since, LatencyListener latencyListener) throws Exception {
        TestWsClient client = new TestWsClient(objectMapper, latencyListener);
        WebSocket ws = httpClient.newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + port + "/ws?matchId=" + matchId + "&since=" + since), client)
                .get(5, TimeUnit.SECONDS);
        client.ws = ws;
        return client;
    }

    private static double percentile(List<Double> sorted, double pct) {
        int idx = (int) Math.ceil((pct / 100.0) * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(sorted.size() - 1, idx)));
    }

    @FunctionalInterface
    interface LatencyListener {
        void onReceive(long seq, long nanoTime);
    }

    static class TestWsClient implements WebSocket.Listener {
        private final ObjectMapper objectMapper;
        private final LatencyListener latencyListener;
        private final StringBuilder partial = new StringBuilder();
        final List<JsonNode> messages = Collections.synchronizedList(new ArrayList<>());
        private volatile WebSocket ws;

        TestWsClient(ObjectMapper objectMapper, LatencyListener latencyListener) {
            this.objectMapper = objectMapper;
            this.latencyListener = latencyListener;
        }

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            partial.append(data);
            if (last) {
                long recvNanos = System.nanoTime();
                JsonNode node = objectMapper.readTree(partial.toString());
                partial.setLength(0);
                messages.add(node);
                if (latencyListener != null && node.has("seq")) {
                    latencyListener.onReceive(node.get("seq").asLong(), recvNanos);
                }
            }
            webSocket.request(1);
            return CompletableFuture.completedFuture(null);
        }

        boolean awaitCount(int expected, long timeout, TimeUnit unit) throws InterruptedException {
            long deadline = System.nanoTime() + unit.toNanos(timeout);
            while (messages.size() < expected && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            return messages.size() >= expected;
        }

        List<Long> receivedSeqs() {
            synchronized (messages) {
                return messages.stream().map(n -> n.get("seq").asLong()).toList();
            }
        }

        void close() {
            if (ws != null) {
                try {
                    ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(2, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                    ws.abort();
                }
            }
        }
    }
}
