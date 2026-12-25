package krikbuzz_backend.controller;

import krikbuzz_backend.dto.CreateBallRequest;
import krikbuzz_backend.dto.CreatePredictionRequest;
import krikbuzz_backend.dto.LeaderboardEntryResponse;
import krikbuzz_backend.entity.*;
import krikbuzz_backend.repository.*;
import krikbuzz_backend.security.AuthenticatedUser;
import krikbuzz_backend.security.JwtService;
import krikbuzz_backend.service.BallService;
import krikbuzz_backend.service.PredictionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PredictionIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private PredictionService predictionService;

    @Autowired
    private BallService ballService;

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
    private JwtService jwtService;

    @Autowired
    private ObjectMapper objectMapper;

    private User fanA;
    private User fanB;
    private User fanC;
    private User admin;
    private String fanAToken;
    private String fanBToken;
    private String fanCToken;
    private String adminToken;

    @BeforeEach
    void setUp() {
        cleanDb();
        matchRepository.save(new Match("demo", "India", "Australia"));
        fanA = userRepository.save(new User("fana@example.com", "hash", "Asha", Role.FAN));
        fanB = userRepository.save(new User("fanb@example.com", "hash", "Bala", Role.FAN));
        fanC = userRepository.save(new User("fanc@example.com", "hash", "Chitra", Role.FAN));
        admin = userRepository.save(new User("admin@example.com", "hash", "Admin", Role.ADMIN));
        fanAToken = jwtService.generateToken(fanA);
        fanBToken = jwtService.generateToken(fanB);
        fanCToken = jwtService.generateToken(fanC);
        adminToken = jwtService.generateToken(admin);
    }

    @AfterEach
    void tearDown() {
        cleanDb();
    }

    private void cleanDb() {
        resultRepository.deleteAll();
        predictionRepository.deleteAll();
        auditRepository.deleteAll();
        ballRepository.deleteAll();
        matchRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    void enforcesAuthRolesBucketValidationDuplicatesAndOverLocking() throws Exception {
        String validJson = """
                {"innings":1,"over":0,"bucket":"6-10"}
                """;

        // Anonymous -> 401
        mockMvc.perform(post("/api/matches/demo/predictions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validJson))
                .andExpect(status().isUnauthorized());

        // ADMIN cannot predict as FAN -> 403
        mockMvc.perform(post("/api/matches/demo/predictions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validJson))
                .andExpect(status().isForbidden());

        // Invalid bucket -> 400
        mockMvc.perform(post("/api/matches/demo/predictions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"innings":1,"over":0,"bucket":"7-12"}
                                """))
                .andExpect(status().isBadRequest());

        // Valid FAN submission (attempts to spoof userId & points are ignored) -> 201
        mockMvc.perform(post("/api/matches/demo/predictions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"innings":1,"over":0,"bucket":"6-10","userId":999,"points":999}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.bucket").value("6-10"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.points").value(0));

        // Duplicate submission -> 409
        mockMvc.perform(post("/api/matches/demo/predictions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validJson))
                .andExpect(status().isConflict());

        // First delivery of over 0 is a WIDE (legalBalls stays 0) — over 0 must STILL be locked!
        ballService.createBall("demo", new CreateBallRequest(1, 0, 0, 1, false, false, "WIDE", "Wide"));

        mockMvc.perform(post("/api/matches/demo/predictions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanBToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validJson))
                .andExpect(status().isConflict());

        // Over 1 has NOT started yet -> FAN B can still predict over 1
        mockMvc.perform(post("/api/matches/demo/predictions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanBToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"innings":1,"over":1,"bucket":"0-5"}
                                """))
                .andExpect(status().isCreated());
    }

    @Test
    void settlesExactAdjacentIncorrectWithExtrasIdempotentlyAndEmitsWsUpdate() throws Exception {
        // Actual over 0 will total 4 runs (bucket "0-5"):
        // Fan A picks 0-5 (exact=10), Fan B picks 6-10 (adjacent=3), Fan C picks 11+ (incorrect=0)
        submitViaApi(fanAToken, 1, 0, "0-5");
        submitViaApi(fanBToken, 1, 0, "6-10");
        submitViaApi(fanCToken, 1, 0, "11+");

        // Connect live WS client to verify prediction_update frame AFTER_COMMIT
        List<JsonNode> wsEvents = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch gotPredictionUpdate = new CountDownLatch(1);
        HttpClient client = HttpClient.newHttpClient();
        WebSocket ws = client.newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + port + "/ws?matchId=demo&since=0"), new WebSocket.Listener() {
                    final StringBuilder partial = new StringBuilder();
                    @Override public void onOpen(WebSocket webSocket) { webSocket.request(1); }
                    @Override public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                        partial.append(data);
                        if (last) {
                            JsonNode node = objectMapper.readTree(partial.toString());
                            partial.setLength(0);
                            wsEvents.add(node);
                            if ("prediction_update".equals(node.get("type").asString())) {
                                gotPredictionUpdate.countDown();
                            }
                        }
                        webSocket.request(1);
                        return CompletableFuture.completedFuture(null);
                    }
                }).get(5, TimeUnit.SECONDS);

        try {
            // Over 0 total = 1 (wide) + 2 (no-ball+1) + 1 (legal) + 0 + 0 + 0 + 0 + 0 = 4 runs -> bucket "0-5"
            ballService.createBall("demo", new CreateBallRequest(1, 0, 0, 1, false, false, "WIDE", "Wd"));
            ballService.createBall("demo", new CreateBallRequest(1, 0, 1, 1, false, false, "NO_BALL", "Nb+1"));
            ballService.createBall("demo", new CreateBallRequest(1, 0, 1, 0, false, true, null, "1"));
            ballService.createBall("demo", new CreateBallRequest(1, 0, 0, 0, false, true, null, "."));
            ballService.createBall("demo", new CreateBallRequest(1, 0, 0, 0, false, true, null, "."));
            ballService.createBall("demo", new CreateBallRequest(1, 0, 0, 0, false, true, null, "."));
            ballService.createBall("demo", new CreateBallRequest(1, 0, 0, 0, false, true, null, "."));

            // Must still be PENDING after 5 legal balls + 2 illegal balls!
            assertEquals(3, predictionRepository.findByMatchIdAndCycleAndInningsAndOverNumberAndStatus(
                    "demo", 1, 1, 0, PredictionStatus.PENDING).size());

            // 6th legal ball completes over 0 and triggers settlement!
            ballService.createBall("demo", new CreateBallRequest(1, 0, 0, 0, false, true, null, "Over complete"));

            assertTrue(gotPredictionUpdate.await(5, TimeUnit.SECONDS), "Expected prediction_update WebSocket frame");

            JsonNode updateFrame = wsEvents.stream()
                    .filter(n -> "prediction_update".equals(n.get("type").asString()))
                    .findFirst().orElseThrow();
            assertEquals(4, updateFrame.get("actualRuns").asInt());
            assertEquals("0-5", updateFrame.get("actualBucket").asString());
            assertEquals(3, updateFrame.get("settledCount").asInt());

            // Idempotency: settling over 0 again settles 0 predictions and does not double points
            assertEquals(0, predictionService.settleOver("demo", 1, 1, 0));

            List<LeaderboardEntryResponse> board = predictionService.getLeaderboard("demo");
            assertEquals(3, board.size());
            // Fan A: exact (+10), Fan B: adjacent (+3), Fan C: incorrect (+0)
            assertEquals(fanA.getId(), board.get(0).userId());
            assertEquals(10, board.get(0).totalPoints());
            assertEquals(1, board.get(0).exactCount());
            assertEquals(fanB.getId(), board.get(1).userId());
            assertEquals(3, board.get(1).totalPoints());
            assertEquals(0, board.get(1).exactCount());
            assertEquals(fanC.getId(), board.get(2).userId());
            assertEquals(0, board.get(2).totalPoints());

            // Verify public leaderboard endpoint returns exact ranked order
            mockMvc.perform(get("/api/matches/demo/leaderboard"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].rank").value(1))
                    .andExpect(jsonPath("$[0].displayName").value("Asha"))
                    .andExpect(jsonPath("$[0].totalPoints").value(10))
                    .andExpect(jsonPath("$[1].totalPoints").value(3))
                    .andExpect(jsonPath("$[2].totalPoints").value(0));

            // Check /predictions/me for Fan A
            mockMvc.perform(get("/api/matches/demo/predictions/me")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanAToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].status").value("SETTLED"))
                    .andExpect(jsonPath("$[0].actualRuns").value(4))
                    .andExpect(jsonPath("$[0].points").value(10));
        } finally {
            ws.abort();
        }
    }

    @Test
    void settlesPartialOverOnInningsEndAndIsolatesCyclesAndInnings() throws Exception {
        // Fan A predicts 0-5 for (cycle 1, innings 1, over 1) and 11+ for (cycle 1, innings 2, over 0)
        submitViaApi(fanAToken, 1, 1, "0-5");
        submitViaApi(fanAToken, 2, 0, "11+");

        // Complete over 0 with 6 wickets, then end innings 1 at 1.3 (partial over 1, 4 runs total -> 0-5 exact!)
        for (int i = 0; i < 6; i++) {
            ballService.createBall("demo", new CreateBallRequest(1, 0, 0, 0, true, true, null, "W"));
        }
        ballService.createBall("demo", new CreateBallRequest(1, 1, 4, 0, true, true, null, "W+4")); // wicket 7
        ballService.createBall("demo", new CreateBallRequest(1, 1, 0, 0, true, true, null, "W"));   // wicket 8
        ballService.createBall("demo", new CreateBallRequest(1, 1, 0, 0, true, true, null, "W"));   // wicket 9
        ballService.createBall("demo", new CreateBallRequest(1, 1, 0, 0, true, true, null, "W"));   // wicket 10 (all out!)

        // Innings 1 partial over 1 must now be settled (10 pts), while innings 2 over 0 stays PENDING!
        List<Prediction> preds = predictionRepository.findByMatchIdAndUserIdOrderByCreatedAtDescIdDesc("demo", fanA.getId());
        Prediction inn1Over1 = preds.stream().filter(p -> p.getInnings() == 1 && p.getOverNumber() == 1).findFirst().orElseThrow();
        Prediction inn2Over0 = preds.stream().filter(p -> p.getInnings() == 2 && p.getOverNumber() == 0).findFirst().orElseThrow();
        assertEquals(PredictionStatus.SETTLED, inn1Over1.getStatus());
        assertEquals(4, inn1Over1.getActualRuns());
        assertEquals(10, inn1Over1.getPoints());
        assertEquals(PredictionStatus.PENDING, inn2Over0.getStatus());

        // Advance match to cycle 2, innings 1, over 0 -> Fan A can predict (cycle 2, inn 1, over 0) separately!
        Match match = matchRepository.findById("demo").orElseThrow();
        match.setCurrentCycle(2);
        match.setCurrentInnings(1);
        match.setTotalRuns(0);
        match.setWickets(0);
        match.setLegalBalls(0);
        matchRepository.save(match);

        mockMvc.perform(post("/api/matches/demo/predictions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"innings":1,"over":0,"bucket":"11+"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cycle").value(2));
    }

    @Test
    void leaderboardTieBreaksByExactCountThenDisplayName() {
        // Fan A: 1 exact (10 pts) = 10 pts, 1 exact
        // Fan B: 3 adjacent (3+3+3) + 0 = 9 pts
        // Fan C: 2 adjacent (3+3) = 6 pts
        // Make Fan A (10 pts, 1 exact) vs Fan B (10 pts, 1 exact) -> alphabetical: Asha before Bala
        // Make Fan C: 3+3+3 = 9 pts (0 exact) -> below both
        saveSettled(fanB.getId(), 1, 1, 0, "6-10", "6-10", 8, 10);
        saveSettled(fanA.getId(), 1, 1, 0, "6-10", "6-10", 8, 10);
        saveSettled(fanC.getId(), 1, 1, 0, "0-5", "6-10", 8, 3);
        saveSettled(fanC.getId(), 1, 1, 1, "0-5", "6-10", 8, 3);
        saveSettled(fanC.getId(), 1, 1, 2, "0-5", "6-10", 8, 3);

        List<LeaderboardEntryResponse> board = predictionService.getLeaderboard("demo");
        assertEquals(fanA.getId(), board.get(0).userId()); // 10 pts, 1 exact, Asha
        assertEquals(fanB.getId(), board.get(1).userId()); // 10 pts, 1 exact, Bala
        assertEquals(fanC.getId(), board.get(2).userId()); // 9 pts, 0 exact
        assertEquals(1, board.get(0).rank());
        assertEquals(2, board.get(1).rank());
        assertEquals(3, board.get(2).rank());

        // Give Fan C 1 more exact (total 19) -> jumps to #1
        saveSettled(fanC.getId(), 1, 1, 3, "11+", "11+", 14, 10);
        // Give Fan B 1 adjacent + Fan A 0 -> Fan C (19) > Fan B (13) > Fan A (10)
        saveSettled(fanB.getId(), 1, 1, 1, "0-5", "6-10", 7, 3);
        board = predictionService.getLeaderboard("demo");
        assertEquals(fanC.getId(), board.get(0).userId());
        assertEquals(fanB.getId(), board.get(1).userId());
        assertEquals(fanA.getId(), board.get(2).userId());
    }

    @Test
    void concurrentDuplicateSubmissionsAllowOnlyOnePrediction() throws Exception {
        int threads = 10;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger successes = new AtomicInteger(0);
        AtomicInteger conflicts = new AtomicInteger(0);
        AuthenticatedUser actor = new AuthenticatedUser(fanA.getId(), fanA.getEmail(), fanA.getName(), Role.FAN);

        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    predictionService.submitPrediction("demo", new CreatePredictionRequest(1, 0, "6-10"), actor);
                    successes.incrementAndGet();
                } catch (ResponseStatusException ex) {
                    if (ex.getStatusCode().value() == 409) {
                        conflicts.incrementAndGet();
                    } else {
                        throw ex;
                    }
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
        pool.shutdownNow();

        assertEquals(1, successes.get());
        assertEquals(threads - 1, conflicts.get());
        assertEquals(1, predictionRepository.findByMatchId("demo").size());
    }

    private void submitViaApi(String token, int innings, int over, String bucket) throws Exception {
        mockMvc.perform(post("/api/matches/demo/predictions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"innings":%d,"over":%d,"bucket":"%s"}
                                """.formatted(innings, over, bucket)))
                .andExpect(status().isCreated());
    }

    private void saveSettled(Long userId, int cycle, int innings, int over,
                             String bucket, String actualBucket, int actualRuns, int points) {
        Prediction p = new Prediction();
        p.setMatchId("demo");
        p.setUserId(userId);
        p.setCycle(cycle);
        p.setInnings(innings);
        p.setOverNumber(over);
        p.setBucket(bucket);
        p.setActualBucket(actualBucket);
        p.setActualRuns(actualRuns);
        p.setPoints(points);
        p.setStatus(PredictionStatus.SETTLED);
        predictionRepository.save(p);
    }
}
