package krikbuzz_backend.controller;

import krikbuzz_backend.dto.BallResponse;
import krikbuzz_backend.dto.CreateBallRequest;
import krikbuzz_backend.dto.CreatePredictionRequest;
import krikbuzz_backend.entity.*;
import krikbuzz_backend.repository.*;
import krikbuzz_backend.security.AuthenticatedUser;
import krikbuzz_backend.security.JwtService;
import krikbuzz_backend.service.BallService;
import krikbuzz_backend.service.MatchService;
import krikbuzz_backend.service.PredictionService;
import krikbuzz_backend.simulator.DemoSimulatorService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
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
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MatchLifecycleIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired private MockMvc mockMvc;
    @Autowired private BallService ballService;
    @Autowired private MatchService matchService;
    @Autowired private PredictionService predictionService;
    @Autowired private DemoSimulatorService simulatorService;
    @Autowired private MatchRepository matchRepository;
    @Autowired private BallRepository ballRepository;
    @Autowired private MatchCycleResultRepository resultRepository;
    @Autowired private PredictionRepository predictionRepository;
    @Autowired private BallCommentaryRepository commentaryRepository;
    @Autowired private ChatMessageRepository chatMessageRepository;
    @Autowired private RoleChangeAuditRepository auditRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private JwtService jwtService;
    @Autowired private TransactionTemplate transactionTemplate;
    @Autowired private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        cleanDb();
        matchRepository.save(new Match("demo", "India", "Australia"));
    }

    @AfterEach
    void tearDown() {
        cleanDb();
    }

    private void cleanDb() {
        resultRepository.deleteAll();
        commentaryRepository.deleteAll();
        chatMessageRepository.deleteAll();
        predictionRepository.deleteAll();
        auditRepository.deleteAll();
        ballRepository.deleteAll();
        matchRepository.deleteAll();
        userRepository.deleteAll();
    }

    private void seedInnings1AllOut(int totalRuns) {
        // Score totalRuns on ball 1 (if > 0) and then 10 wickets
        if (totalRuns > 0) {
            ballService.createBall("demo", new CreateBallRequest(1, 0, totalRuns, 0, false, true, null, "Runs"));
        }
        int legal = totalRuns > 0 ? 1 : 0;
        for (int i = 0; i < 10; i++) {
            ballService.createBall("demo", new CreateBallRequest(1, (legal + i) / 6, 0, 0, true, true, null, "W"));
        }
    }

    @Test
    void boundaryWinSettlesPartialOverBroadcastsInOrderAndStartsNextCycle() throws Exception {
        User fan = userRepository.save(new User("lc-fan2@example.com", "hash", "Asha", Role.FAN));
        AuthenticatedUser fanActor = new AuthenticatedUser(fan.getId(), fan.getEmail(), fan.getName(), Role.FAN);
        seedInnings1AllOut(3); // target = 4

        // Predict innings 2 over 0 BEFORE first ball of innings 2
        predictionService.submitPrediction("demo", new CreatePredictionRequest(2, 0, "0-5"), fanActor);

        OrderedWsClient ws = connectWs();
        try {
            // Winning boundary (FOUR -> 4 >= target 4) ends chase mid-over on ball 0.1!
            BallResponse winning = ballService.createBall(
                    "demo", new CreateBallRequest(2, 0, 4, 0, false, true, null, "Winning FOUR")
            );
            assertEquals(12L, winning.seq());

            // Manual extra ball after target reached MUST be rejected with 400
            assertThrows(ResponseStatusException.class, () ->
                    ballService.createBall("demo", new CreateBallRequest(2, 0, 1, 0, false, true, null, "After win"))
            );

            // Partial over prediction MUST already be SETTLED with exact points (10)
            Prediction pred = predictionRepository.findByMatchId("demo").get(0);
            assertEquals(PredictionStatus.SETTLED, pred.getStatus());
            assertEquals(4, pred.getActualRuns());
            assertEquals(10, pred.getPoints());

            // Durable result persisted exactly once
            MatchCycleResult saved = resultRepository.findByMatchIdAndCycle("demo", 1).orElseThrow();
            assertEquals(MatchOutcome.WIN, saved.getOutcome());
            assertEquals("Australia", saved.getWinnerTeam());
            assertEquals(MarginType.WICKETS, saved.getMarginType());
            assertEquals(10, saved.getMarginValue());
            assertEquals("Australia won by 10 wickets", saved.getResultSummary());
            assertEquals(InningsEndReason.TARGET_REACHED, saved.getEndReason());
            assertEquals(12L, saved.getFinalSeq());

            // Next simulated ball rolls over automatically to cycle 2, innings 1, global seq 13
            BallResponse cycle2Ball = ballService.createSimulatedBall(
                    "demo", 20, s -> new CreateBallRequest(s.innings(), s.overNumber(), 1, 0, false, true, null, "Cycle 2 opener")
            );
            assertEquals(13L, cycle2Ball.seq());
            assertEquals(1, cycle2Ball.innings());

            Match afterRollover = matchRepository.findById("demo").orElseThrow();
            assertEquals(2, afterRollover.getCurrentCycle());
            assertEquals(1, afterRollover.getCurrentInnings());
            assertEquals(1, afterRollover.getTotalRuns());
            assertEquals(13, ballRepository.findByMatchIdOrderBySeqAsc("demo").size());

            // Verify strict WebSocket outbound order:
            // ball(#12) -> match_result(cycle=1) -> prediction_update -> cycle_started(cycle=2) -> ball(#13)
            assertTrue(ws.awaitCount(5, 5, TimeUnit.SECONDS));
            assertEquals("ball", ws.events.get(0).get("type").asString());
            assertEquals(12L, ws.events.get(0).get("seq").asLong());
            assertEquals("match_result", ws.events.get(1).get("type").asString());
            assertEquals(1, ws.events.get(1).get("cycle").asInt());
            assertEquals("Australia", ws.events.get(1).get("winnerTeam").asString());
            assertEquals("prediction_update", ws.events.get(2).get("type").asString());
            assertEquals("cycle_started", ws.events.get(3).get("type").asString());
            assertEquals(2, ws.events.get(3).get("cycle").asInt());
            assertEquals(1, ws.events.get(3).get("previousCycle").asInt());
            assertEquals("ball", ws.events.get(4).get("type").asString());
            assertEquals(13L, ws.events.get(4).get("seq").asLong());

            // Public GET /api/matches/demo/results returns cycle 1 without JWT
            mockMvc.perform(get("/api/matches/demo/results"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].cycle").value(1))
                    .andExpect(jsonPath("$[0].target").value(4))
                    .andExpect(jsonPath("$[0].outcome").value("WIN"))
                    .andExpect(jsonPath("$[0].winnerTeam").value("Australia"))
                    .andExpect(jsonPath("$[0].marginType").value("WICKETS"))
                    .andExpect(jsonPath("$[0].marginValue").value(10))
                    .andExpect(jsonPath("$[0].endReason").value("TARGET_REACHED"));

            // Unknown match -> 404
            mockMvc.perform(get("/api/matches/missing/results"))
                    .andExpect(status().isNotFound());

            // Reconciliation preserves completed result and cycle 2 summary without duplicating
            matchService.reconcileMatchSummary("demo");
            assertEquals(1, resultRepository.count());
        } finally {
            ws.close();
        }
    }

    @Test
    void targetReachedViaWideNoBallByeAndLegByeAllEndChaseImmediately() {
        for (String extraType : new String[]{"WIDE", "NO_BALL", "BYE", "LEG_BYE"}) {
            cleanDb();
            matchRepository.save(new Match("demo", "India", "Australia"));
            seedInnings1AllOut(0); // target = 1

            boolean legal = "BYE".equals(extraType) || "LEG_BYE".equals(extraType);
            ballService.createBall("demo", new CreateBallRequest(2, 0, 0, 1, false, legal, extraType, extraType));

            MatchCycleResult res = resultRepository.findByMatchIdAndCycle("demo", 1).orElseThrow();
            assertEquals(MatchOutcome.WIN, res.getOutcome(), extraType);
            assertEquals("Australia", res.getWinnerTeam(), extraType);
            assertEquals(InningsEndReason.TARGET_REACHED, res.getEndReason(), extraType);
            assertEquals(legal ? 1 : 0, res.getInnings2LegalBalls(), extraType);
            assertEquals(10, res.getMarginValue(), extraType);

            assertThrows(ResponseStatusException.class, () ->
                    ballService.createBall("demo", new CreateBallRequest(2, 0, 1, 0, false, true, null, "Blocked"))
            );
        }
    }

    @Test
    void handlesAllOutLossOversCompletedLossExactTieAndRollbackAtomicity() {
        // 1. All-out below target -> Team A wins by runs
        seedInnings1AllOut(10); // target = 11
        ballService.createBall("demo", new CreateBallRequest(2, 0, 4, 0, false, true, null, "4"));
        for (int i = 0; i < 10; i++) {
            ballService.createBall("demo", new CreateBallRequest(2, (1 + i) / 6, 0, 0, true, true, null, "W"));
        }
        MatchCycleResult allOut = resultRepository.findByMatchIdAndCycle("demo", 1).orElseThrow();
        assertEquals(MatchOutcome.WIN, allOut.getOutcome());
        assertEquals("India", allOut.getWinnerTeam());
        assertEquals(MarginType.RUNS, allOut.getMarginType());
        assertEquals(6, allOut.getMarginValue());
        assertEquals("India won by 6 runs", allOut.getResultSummary());
        assertEquals(InningsEndReason.ALL_OUT, allOut.getEndReason());

        // 2. 20 overs below target -> Team A wins by runs
        cleanDb();
        matchRepository.save(new Match("demo", "India", "Australia"));
        seedInnings1AllOut(10); // target = 11
        for (int i = 0; i < 120; i++) {
            ballService.createBall("demo", new CreateBallRequest(2, i / 6, 0, 0, false, true, null, "Dot"));
        }
        MatchCycleResult oversLoss = resultRepository.findByMatchIdAndCycle("demo", 1).orElseThrow();
        assertEquals("India", oversLoss.getWinnerTeam());
        assertEquals(MarginType.RUNS, oversLoss.getMarginType());
        assertEquals(10, oversLoss.getMarginValue());
        assertEquals(InningsEndReason.OVERS_COMPLETED, oversLoss.getEndReason());
        assertThrows(ResponseStatusException.class, () ->
                ballService.createBall("demo", new CreateBallRequest(2, 20, 1, 0, false, true, null, "Over 21"))
        );

        // 3. Exact tie -> outcome=TIE, winnerTeam=null, marginType=NONE, marginValue=0
        cleanDb();
        matchRepository.save(new Match("demo", "India", "Australia"));
        seedInnings1AllOut(6); // target = 7
        ballService.createBall("demo", new CreateBallRequest(2, 0, 6, 0, false, true, null, "Six ties it"));
        for (int i = 0; i < 10; i++) {
            ballService.createBall("demo", new CreateBallRequest(2, (1 + i) / 6, 0, 0, true, true, null, "W"));
        }
        MatchCycleResult tie = resultRepository.findByMatchIdAndCycle("demo", 1).orElseThrow();
        assertEquals(MatchOutcome.TIE, tie.getOutcome());
        assertNull(tie.getWinnerTeam());
        assertEquals(MarginType.NONE, tie.getMarginType());
        assertEquals(0, tie.getMarginValue());
        assertEquals("Match tied", tie.getResultSummary());

        // 4. Rolled-back deciding ball saves NO result and sends NO event
        cleanDb();
        matchRepository.save(new Match("demo", "India", "Australia"));
        seedInnings1AllOut(3); // target = 4
        assertThrows(RuntimeException.class, () -> transactionTemplate.execute(status -> {
            ballService.createBall("demo", new CreateBallRequest(2, 0, 4, 0, false, true, null, "Rolled back win"));
            throw new RuntimeException("Rollback deciding ball");
        }));
        assertEquals(0, resultRepository.count());
        assertEquals(11, ballRepository.count());
    }

    @Test
    void legacyCompletedInningsTwoWithoutResultIsFinalizedBeforeRolloverWithoutDuplication() {
        // Seed innings 1 (10 runs) and innings 2 (4 runs, 10 wickets) directly without MatchCycleResult
        seedInnings1AllOut(10);
        ballService.createBall("demo", new CreateBallRequest(2, 0, 4, 0, false, true, null, "4"));
        for (int i = 0; i < 10; i++) {
            ballService.createBall("demo", new CreateBallRequest(2, (1 + i) / 6, 0, 0, true, true, null, "W"));
        }
        // Delete result row to simulate pre-8.4.2 legacy completed cycle
        resultRepository.deleteAll();
        assertEquals(0, resultRepository.count());

        BallResponse opener = ballService.createSimulatedBall(
                "demo", 20, s -> new CreateBallRequest(s.innings(), s.overNumber(), 2, 0, false, true, null, "Cycle 2")
        );
        assertEquals(1, opener.innings());
        assertEquals(23L, opener.seq());

        MatchCycleResult backfilled = resultRepository.findByMatchIdAndCycle("demo", 1).orElseThrow();
        assertEquals("India", backfilled.getWinnerTeam());
        assertEquals(6, backfilled.getMarginValue());
        assertEquals(InningsEndReason.ALL_OUT, backfilled.getEndReason());
        assertEquals(1, resultRepository.count());
    }

    @Test
    void rejectsPredictionsAfterCompletedChaseAllOutOversAndWhenSimulatorStopped() {
        User fan = userRepository.save(new User("lc-lock@example.com", "hash", "Asha", Role.FAN));
        AuthenticatedUser winActor = new AuthenticatedUser(fan.getId(), fan.getEmail(), fan.getName(), Role.FAN);

        // 1. Valid prediction while match is live succeeds
        var valid = predictionService.submitPrediction("demo", new CreatePredictionRequest(1, 0, "0-5"), winActor);
        assertEquals(PredictionStatus.PENDING.name(), valid.status());

        // 2. Winning delivery in innings 2 locks further predictions (including when simulator is stopped)
        seedInnings1AllOut(3); // target = 4
        ballService.createBall("demo", new CreateBallRequest(2, 0, 4, 0, false, true, null, "Winning FOUR"));
        simulatorService.stop();
        assertFalse(simulatorService.isRunning());
        ResponseStatusException afterWinEx = assertThrows(ResponseStatusException.class, () ->
                predictionService.submitPrediction("demo", new CreatePredictionRequest(2, 1, "6-10"), winActor)
        );
        assertEquals(409, afterWinEx.getStatusCode().value());

        // 3. All-out innings 2 below target locks further predictions
        cleanDb();
        matchRepository.save(new Match("demo", "India", "Australia"));
        fan = userRepository.save(new User("lc-lock2@example.com", "hash", "Asha", Role.FAN));
        AuthenticatedUser allOutActor = new AuthenticatedUser(fan.getId(), fan.getEmail(), fan.getName(), Role.FAN);
        seedInnings1AllOut(10); // target = 11
        for (int i = 0; i < 10; i++) {
            ballService.createBall("demo", new CreateBallRequest(2, i / 6, 0, 0, true, true, null, "W"));
        }
        ResponseStatusException afterAllOutEx = assertThrows(ResponseStatusException.class, () ->
                predictionService.submitPrediction("demo", new CreatePredictionRequest(2, 2, "0-5"), allOutActor)
        );
        assertEquals(409, afterAllOutEx.getStatusCode().value());

        // 4. Overs exhausted in innings 2 locks further predictions (also verifies legacy/no-result targetReached path)
        cleanDb();
        matchRepository.save(new Match("demo", "India", "Australia"));
        fan = userRepository.save(new User("lc-lock3@example.com", "hash", "Asha", Role.FAN));
        AuthenticatedUser oversActor = new AuthenticatedUser(fan.getId(), fan.getEmail(), fan.getName(), Role.FAN);
        seedInnings1AllOut(10); // target = 11
        for (int i = 0; i < 120; i++) {
            ballService.createBall("demo", new CreateBallRequest(2, i / 6, 0, 0, false, true, null, "Dot"));
        }
        ResponseStatusException afterOversEx = assertThrows(ResponseStatusException.class, () ->
                predictionService.submitPrediction("demo", new CreatePredictionRequest(2, 19, "0-5"), oversActor)
        );
        assertEquals(409, afterOversEx.getStatusCode().value());

        // 5. Even if MatchCycleResult were absent after target reached, targetReached guard still rejects with 409
        cleanDb();
        matchRepository.save(new Match("demo", "India", "Australia"));
        fan = userRepository.save(new User("lc-lock4@example.com", "hash", "Asha", Role.FAN));
        AuthenticatedUser targetOnlyActor = new AuthenticatedUser(fan.getId(), fan.getEmail(), fan.getName(), Role.FAN);
        seedInnings1AllOut(3); // target = 4
        ballService.createBall("demo", new CreateBallRequest(2, 0, 4, 0, false, true, null, "Win"));
        resultRepository.deleteAll();
        ResponseStatusException targetOnlyEx = assertThrows(ResponseStatusException.class, () ->
                predictionService.submitPrediction("demo", new CreatePredictionRequest(2, 1, "6-10"), targetOnlyActor)
        );
        assertEquals(409, targetOnlyEx.getStatusCode().value());
    }

    @Test
    void concurrentPredictionWaitsForInFlightWinningBallAndLeavesNoOrphanPending() throws Exception {
        User fan = userRepository.save(new User("lc-race@example.com", "hash", "Asha", Role.FAN));
        AuthenticatedUser fanActor = new AuthenticatedUser(fan.getId(), fan.getEmail(), fan.getName(), Role.FAN);
        seedInnings1AllOut(3); // target = 4

        CountDownLatch winningBallUncommitted = new CountDownLatch(1);
        CountDownLatch predictionAttemptStarted = new CountDownLatch(1);
        AtomicReference<Throwable> predictionError = new AtomicReference<>();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> winFuture = pool.submit(() -> transactionTemplate.execute(status -> {
                ballService.createBall("demo", new CreateBallRequest(2, 0, 4, 0, false, true, null, "Winning FOUR"));
                winningBallUncommitted.countDown();
                try {
                    assertTrue(predictionAttemptStarted.await(5, TimeUnit.SECONDS));
                    // Give submitPrediction time to block on the pessimistic matches-row lock
                    Thread.sleep(150);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                return null;
            }));

            Future<?> predFuture = pool.submit(() -> {
                try {
                    assertTrue(winningBallUncommitted.await(5, TimeUnit.SECONDS));
                    predictionAttemptStarted.countDown();
                    predictionService.submitPrediction("demo", new CreatePredictionRequest(2, 1, "6-10"), fanActor);
                } catch (Throwable ex) {
                    predictionError.set(ex);
                }
            });

            winFuture.get(10, TimeUnit.SECONDS);
            predFuture.get(10, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertInstanceOf(ResponseStatusException.class, predictionError.get());
        assertEquals(409, ((ResponseStatusException) predictionError.get()).getStatusCode().value());
        assertEquals(0, predictionRepository.findByMatchId("demo").size());
        assertEquals(1, resultRepository.count());
    }

    @Test
    void rejectsPrematureManualInningsTwoAndAllowsValidTransitions() {
        // 1. Premature manual innings 2 while innings 1 is still active -> 400
        ballService.createBall("demo", new CreateBallRequest(1, 0, 4, 0, false, true, null, "FOUR"));
        ResponseStatusException prematureEx = assertThrows(ResponseStatusException.class, () ->
                ballService.createBall("demo", new CreateBallRequest(2, 0, 1, 0, false, true, null, "Too early"))
        );
        assertEquals(400, prematureEx.getStatusCode().value());
        Match stillInnings1 = matchRepository.findById("demo").orElseThrow();
        assertEquals(1, stillInnings1.getCurrentInnings());
        assertEquals(1, ballRepository.count());

        // 2. Manual transition after 10 wickets -> allowed
        for (int i = 0; i < 10; i++) {
            ballService.createBall("demo", new CreateBallRequest(1, (1 + i) / 6, 0, 0, true, true, null, "W"));
        }
        BallResponse inn2AfterAllOut = ballService.createBall(
                "demo", new CreateBallRequest(2, 0, 2, 0, false, true, null, "Valid I2")
        );
        assertEquals(2, inn2AfterAllOut.innings());

        // 3. Manual transition after 20 overs completion -> allowed
        cleanDb();
        matchRepository.save(new Match("demo", "India", "Australia"));
        for (int i = 0; i < 120; i++) {
            ballService.createBall("demo", new CreateBallRequest(1, i / 6, 1, 0, false, true, null, "1"));
        }
        BallResponse inn2AfterOvers = ballService.createBall(
                "demo", new CreateBallRequest(2, 0, 3, 0, false, true, null, "Valid I2 after 20 ov")
        );
        assertEquals(2, inn2AfterOvers.innings());
        assertEquals(121L, inn2AfterOvers.seq());
    }

    @Test
    void rejectsWinningRunCombinedWithTenthWicketOnSameDelivery() {
        seedInnings1AllOut(3); // target = 4
        // Lose 9 wickets in innings 2 without reaching target
        for (int i = 0; i < 9; i++) {
            ballService.createBall("demo", new CreateBallRequest(2, i / 6, 0, 0, true, true, null, "W"));
        }
        long ballsBefore = ballRepository.count();

        // Attempting 4 runs + 10th wicket on the same delivery must be rejected with 400
        ResponseStatusException invalidEx = assertThrows(ResponseStatusException.class, () ->
                ballService.createBall("demo", new CreateBallRequest(2, 1, 4, 0, true, true, null, "Invalid win+W10"))
        );
        assertEquals(400, invalidEx.getStatusCode().value());
        assertEquals(ballsBefore, ballRepository.count());
        assertEquals(0, resultRepository.count());
        assertEquals(9, matchRepository.findById("demo").orElseThrow().getWickets());

        // Valid winning boundary without losing 10th wicket succeeds -> won by 1 wicket
        ballService.createBall("demo", new CreateBallRequest(2, 1, 4, 0, false, true, null, "Winning FOUR"));
        MatchCycleResult saved = resultRepository.findByMatchIdAndCycle("demo", 1).orElseThrow();
        assertEquals("Australia won by 1 wicket", saved.getResultSummary());
        assertEquals(1, saved.getMarginValue());
    }

    @Test
    void midOverChaseWinVoidsFutureOversExcludesFromLeaderboardAndPreservesHistory() throws Exception {
        User fanA = userRepository.save(new User("void-a@example.com", "hash", "Asha", Role.FAN));
        User fanB = userRepository.save(new User("void-b@example.com", "hash", "Bala", Role.FAN));
        AuthenticatedUser actorA = new AuthenticatedUser(fanA.getId(), fanA.getEmail(), fanA.getName(), Role.FAN);
        AuthenticatedUser actorB = new AuthenticatedUser(fanB.getId(), fanB.getEmail(), fanB.getName(), Role.FAN);
        String tokenB = jwtService.generateToken(fanB);

        seedInnings1AllOut(3); // target = 4
        // Fan A predicts over 0 (will play partially) AND over 19 (unplayed future over)
        predictionService.submitPrediction("demo", new CreatePredictionRequest(2, 0, "0-5"), actorA);
        predictionService.submitPrediction("demo", new CreatePredictionRequest(2, 19, "6-10"), actorA);
        // Fan B predicts ONLY unplayed future over 19
        predictionService.submitPrediction("demo", new CreatePredictionRequest(2, 19, "11+"), actorB);

        // Winning delivery on ball 0.1 ends chase immediately
        ballService.createBall("demo", new CreateBallRequest(2, 0, 4, 0, false, true, null, "Winning FOUR"));

        List<Prediction> fanAPreds = predictionRepository.findByMatchIdAndUserIdOrderByCreatedAtDescIdDesc("demo", fanA.getId());
        Prediction fanAOver0 = fanAPreds.stream().filter(p -> p.getOverNumber() == 0).findFirst().orElseThrow();
        Prediction fanAOver19 = fanAPreds.stream().filter(p -> p.getOverNumber() == 19).findFirst().orElseThrow();
        assertEquals(PredictionStatus.SETTLED, fanAOver0.getStatus());
        assertEquals(10, fanAOver0.getPoints());
        assertEquals(4, fanAOver0.getActualRuns());
        assertEquals("0-5", fanAOver0.getActualBucket());

        assertEquals(PredictionStatus.VOID, fanAOver19.getStatus());
        assertEquals(0, fanAOver19.getPoints());
        assertNull(fanAOver19.getActualRuns());
        assertNull(fanAOver19.getActualBucket());
        assertNotNull(fanAOver19.getSettledAt());

        Prediction fanBOver19 = predictionRepository
                .findByMatchIdAndUserIdOrderByCreatedAtDescIdDesc("demo", fanB.getId()).get(0);
        assertEquals(PredictionStatus.VOID, fanBOver19.getStatus());
        assertEquals(0, fanBOver19.getPoints());
        assertNull(fanBOver19.getActualRuns());
        assertNull(fanBOver19.getActualBucket());

        // Leaderboard counts only Fan A's 1 settled prediction; Fan B (VOID-only) must NOT appear
        var board = predictionService.getLeaderboard("demo");
        assertEquals(1, board.size());
        assertEquals(fanA.getId(), board.get(0).userId());
        assertEquals(10, board.get(0).totalPoints());
        assertEquals(1, board.get(0).exactCount());
        assertEquals(1, board.get(0).predictionsCount());

        // /predictions/me history still exposes Fan B's VOID prediction with original fields
        mockMvc.perform(get("/api/matches/demo/predictions/me")
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("VOID"))
                .andExpect(jsonPath("$[0].over").value(19))
                .andExpect(jsonPath("$[0].points").value(0))
                .andExpect(jsonPath("$[0].actualRuns").isEmpty())
                .andExpect(jsonPath("$[0].actualBucket").isEmpty());

        // Idempotency: re-invoking voidUnplayedOvers updates 0 rows and preserves terminal states
        var voidedAt = fanAOver19.getSettledAt();
        var settledAt = fanAOver0.getSettledAt();
        assertEquals(0, predictionService.voidUnplayedOvers("demo", 1, 2, 0));
        Prediction afterA0 = predictionRepository.findById(fanAOver0.getId()).orElseThrow();
        Prediction afterA19 = predictionRepository.findById(fanAOver19.getId()).orElseThrow();
        assertEquals(PredictionStatus.SETTLED, afterA0.getStatus());
        assertEquals(settledAt, afterA0.getSettledAt());
        assertEquals(PredictionStatus.VOID, afterA19.getStatus());
        assertEquals(voidedAt, afterA19.getSettledAt());
    }

    @Test
    void inningsOneAndInningsTwoAllOutVoidOnlyOwnFutureOversAndOversExhaustionVoidsNone() {
        // 1. Innings 1 all-out voids future innings-1 overs while keeping innings-2 over 0 PENDING
        User fan = userRepository.save(new User("void-allout@example.com", "hash", "Asha", Role.FAN));
        AuthenticatedUser actor = new AuthenticatedUser(fan.getId(), fan.getEmail(), fan.getName(), Role.FAN);
        predictionService.submitPrediction("demo", new CreatePredictionRequest(1, 1, "0-5"), actor);
        predictionService.submitPrediction("demo", new CreatePredictionRequest(1, 15, "6-10"), actor);
        predictionService.submitPrediction("demo", new CreatePredictionRequest(2, 0, "0-5"), actor);
        predictionService.submitPrediction("demo", new CreatePredictionRequest(2, 19, "11+"), actor);

        // Score 10 on ball 0, then 10 wickets (all out at over 1.4)
        ballService.createBall("demo", new CreateBallRequest(1, 0, 10, 0, false, true, null, "10"));
        for (int i = 0; i < 10; i++) {
            ballService.createBall("demo", new CreateBallRequest(1, (1 + i) / 6, 0, 0, true, true, null, "W"));
        }

        List<Prediction> afterI1 = predictionRepository.findByMatchId("demo");
        assertEquals(PredictionStatus.SETTLED, findPred(afterI1, 1, 1).getStatus());
        assertEquals(PredictionStatus.VOID, findPred(afterI1, 1, 15).getStatus());
        assertEquals(PredictionStatus.PENDING, findPred(afterI1, 2, 0).getStatus());
        assertEquals(PredictionStatus.PENDING, findPred(afterI1, 2, 19).getStatus());

        // 2. Innings 2 all-out at over 1.3 voids innings-2 over 19 while settling innings-2 over 0
        for (int i = 0; i < 10; i++) {
            ballService.createBall("demo", new CreateBallRequest(2, i / 6, 0, 0, true, true, null, "W"));
        }
        List<Prediction> afterI2 = predictionRepository.findByMatchId("demo");
        assertEquals(PredictionStatus.SETTLED, findPred(afterI2, 2, 0).getStatus());
        assertEquals(PredictionStatus.VOID, findPred(afterI2, 2, 19).getStatus());

        // 3. Overs exhaustion (20 overs): over 19 settles normally, 0 VOID rows created
        cleanDb();
        matchRepository.save(new Match("demo", "India", "Australia"));
        fan = userRepository.save(new User("void-overs@example.com", "hash", "Asha", Role.FAN));
        actor = new AuthenticatedUser(fan.getId(), fan.getEmail(), fan.getName(), Role.FAN);
        seedInnings1AllOut(10); // target = 11
        predictionService.submitPrediction("demo", new CreatePredictionRequest(2, 19, "0-5"), actor);
        for (int i = 0; i < 120; i++) {
            ballService.createBall("demo", new CreateBallRequest(2, i / 6, 0, 0, false, true, null, "Dot"));
        }
        List<Prediction> afterOvers = predictionRepository.findByMatchId("demo");
        assertEquals(1, afterOvers.size());
        assertEquals(PredictionStatus.SETTLED, afterOvers.get(0).getStatus());
        assertEquals(10, afterOvers.get(0).getPoints());
        assertTrue(afterOvers.stream().noneMatch(p -> p.getStatus() == PredictionStatus.VOID));
    }

    @Test
    void rolledBackWinningDeliveryLeavesFutureOverPredictionPendingAndSavesNoResult() {
        User fan = userRepository.save(new User("void-rb@example.com", "hash", "Asha", Role.FAN));
        AuthenticatedUser actor = new AuthenticatedUser(fan.getId(), fan.getEmail(), fan.getName(), Role.FAN);
        seedInnings1AllOut(3); // target = 4

        predictionService.submitPrediction("demo", new CreatePredictionRequest(2, 0, "0-5"), actor);
        predictionService.submitPrediction("demo", new CreatePredictionRequest(2, 19, "6-10"), actor);

        assertThrows(RuntimeException.class, () -> transactionTemplate.execute(status -> {
            ballService.createBall("demo", new CreateBallRequest(2, 0, 4, 0, false, true, null, "Rolled back win"));
            throw new RuntimeException("Rollback after deciding ball");
        }));

        List<Prediction> preds = predictionRepository.findByMatchId("demo");
        assertEquals(PredictionStatus.PENDING, findPred(preds, 2, 0).getStatus());
        assertEquals(PredictionStatus.PENDING, findPred(preds, 2, 19).getStatus());
        assertEquals(0, resultRepository.count());
        assertEquals(11, ballRepository.count());
    }

    private Prediction findPred(List<Prediction> list, int innings, int over) {
        return list.stream()
                .filter(p -> p.getInnings() == innings && p.getOverNumber() == over)
                .findFirst()
                .orElseThrow();
    }

    private OrderedWsClient connectWs() throws Exception {
        OrderedWsClient client = new OrderedWsClient(objectMapper);
        client.ws = HttpClient.newHttpClient().newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + port + "/ws?matchId=demo&since=11"), client)
                .get(5, TimeUnit.SECONDS);
        Thread.sleep(80);
        return client;
    }

    static class OrderedWsClient implements WebSocket.Listener {
        private final ObjectMapper mapper;
        private final StringBuilder partial = new StringBuilder();
        final List<JsonNode> events = Collections.synchronizedList(new ArrayList<>());
        volatile WebSocket ws;

        OrderedWsClient(ObjectMapper mapper) {
            this.mapper = mapper;
        }

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            partial.append(data);
            if (last) {
                events.add(mapper.readTree(partial.toString()));
                partial.setLength(0);
            }
            webSocket.request(1);
            return CompletableFuture.completedFuture(null);
        }

        boolean awaitCount(int expected, long timeout, TimeUnit unit) throws InterruptedException {
            long deadline = System.nanoTime() + unit.toNanos(timeout);
            while (events.size() < expected && System.nanoTime() < deadline) {
                Thread.sleep(15);
            }
            return events.size() >= expected;
        }

        void close() {
            if (ws != null) ws.abort();
        }
    }
}
