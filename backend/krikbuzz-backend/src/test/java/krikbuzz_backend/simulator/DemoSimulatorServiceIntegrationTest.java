package krikbuzz_backend.simulator;

import krikbuzz_backend.dto.BallResponse;
import krikbuzz_backend.dto.CreateBallRequest;
import krikbuzz_backend.entity.Ball;
import krikbuzz_backend.entity.Match;
import krikbuzz_backend.repository.BallRepository;
import krikbuzz_backend.repository.MatchCycleResultRepository;
import krikbuzz_backend.repository.MatchRepository;
import krikbuzz_backend.service.BallService;
import krikbuzz_backend.service.MatchService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
class DemoSimulatorServiceIntegrationTest {

    @Autowired
    private DemoSimulatorService simulatorService;

    @Autowired
    private BallService ballService;

    @Autowired
    private MatchService matchService;

    @Autowired
    private MatchRepository matchRepository;

    @Autowired
    private BallRepository ballRepository;

    @Autowired
    private MatchCycleResultRepository resultRepository;

    @BeforeEach
    void setUp() {
        simulatorService.stop();
        simulatorService.setTickOverrideForTests(null);
        simulatorService.setCycleTransitionDelayMsForTests(0L);
        simulatorService.setClockForTests(Clock.systemUTC());
        simulatorService.resetTransitionStateForTests();
        resultRepository.deleteAll();
        ballRepository.deleteAll();
        matchRepository.deleteAll();
        matchRepository.save(new Match("demo", "India", "Australia"));
    }

    @AfterEach
    void tearDown() {
        simulatorService.stop();
        simulatorService.setTickOverrideForTests(null);
    }

    @Test
    void resumesContinuouslyFromExistingNeonStyleDemoBaseline() {
        // Seed legacy seq 1..4 totaling 7 runs, 4 legal balls, cycle 1, innings 1; match summary stale at 0/0
        saveRawBall("demo", 1L, 1, 1, 0, 1, 0, false, true);
        saveRawBall("demo", 2L, 1, 1, 0, 4, 0, false, true);
        saveRawBall("demo", 3L, 1, 1, 0, 0, 0, false, true);
        saveRawBall("demo", 4L, 1, 1, 0, 2, 0, false, true);

        assertTrue(matchService.reconcileMatchSummary("demo"));
        BallResponse fifth = simulatorService.step();

        assertEquals(5L, fifth.seq());
        assertEquals(1, fifth.innings());

        Match demo = matchRepository.findById("demo").orElseThrow();
        assertEquals(1, demo.getCurrentCycle());
        assertEquals(1, demo.getCurrentInnings());
        assertEquals(7 + fifth.totalRuns(), demo.getTotalRuns());
        assertEquals(4 + (fifth.legalDelivery() ? 1 : 0), demo.getLegalBalls());
        assertEquals(fifth.wicket() ? 1 : 0, demo.getWickets());
    }

    @Test
    void transitionsInningsAndCyclesForeverWithoutDeletingBallsOrResettingSeq() {
        // Complete innings 1 (6 runs, 10 wickets -> target 7) in cycle 1
        ballService.createBall("demo", new CreateBallRequest(1, 0, 6, 0, false, true, null, "SIX"));
        for (int i = 0; i < 10; i++) {
            ballService.createBall("demo", new CreateBallRequest(1, (1 + i) / 6, 0, 0, true, true, null, "W"));
        }
        assertEquals(11L, ballService.getLatestSeq("demo"));

        // First simulated ball after all-out starts innings 2 in cycle 1 (4 < target 7, chase continues)
        BallResponse firstInningsTwo = ballService.createSimulatedBall(
                "demo", 20, s -> new CreateBallRequest(s.innings(), s.overNumber(), 4, 0, false, true, null, "FOUR")
        );
        assertEquals(12L, firstInningsTwo.seq());
        assertEquals(2, firstInningsTwo.innings());
        assertEquals(0, firstInningsTwo.overNumber());

        Match afterI1 = matchRepository.findById("demo").orElseThrow();
        assertEquals(1, afterI1.getCurrentCycle());
        assertEquals(2, afterI1.getCurrentInnings());
        assertEquals(4, afterI1.getTotalRuns());
        assertEquals(0, afterI1.getWickets());
        assertEquals(1, afterI1.getLegalBalls());

        // Complete innings 2 (10 wickets, 4 < target 7) in cycle 1
        for (int i = 0; i < 10; i++) {
            int over = (1 + i) / 6;
            ballService.createBall("demo", new CreateBallRequest(2, over, 0, 0, true, true, null, "W"));
        }
        assertEquals(22L, ballService.getLatestSeq("demo"));

        // Next simulated ball must increment cycle -> 2, reset innings -> 1, keep ALL 22 prior balls, seq -> 23
        BallResponse firstCycleTwo = ballService.createSimulatedBall(
                "demo", 20, s -> new CreateBallRequest(s.innings(), s.overNumber(), 6, 0, false, true, null, "SIX")
        );
        assertEquals(23L, firstCycleTwo.seq());
        assertEquals(1, firstCycleTwo.innings());
        assertEquals(0, firstCycleTwo.overNumber());

        Match afterCycleRollover = matchRepository.findById("demo").orElseThrow();
        assertEquals(2, afterCycleRollover.getCurrentCycle());
        assertEquals(1, afterCycleRollover.getCurrentInnings());
        assertEquals(6, afterCycleRollover.getTotalRuns());
        assertEquals(0, afterCycleRollover.getWickets());
        assertEquals(1, afterCycleRollover.getLegalBalls());
        assertEquals(23, ballRepository.findByMatchIdOrderBySeqAsc("demo").size());

        // Verify reconciliation strictly scopes to (currentCycle=2, currentInnings=1)
        afterCycleRollover.setTotalRuns(999);
        matchRepository.save(afterCycleRollover);
        assertTrue(matchService.reconcileMatchSummary("demo"));
        Match reconciled = matchRepository.findById("demo").orElseThrow();
        assertEquals(6, reconciled.getTotalRuns());
        assertEquals(0, reconciled.getWickets());
        assertEquals(1, reconciled.getLegalBalls());
    }

    @Test
    void rollsOverInningsAfterTwentyOversLimit() {
        for (int i = 0; i < 120; i++) {
            ballService.createBall("demo", new CreateBallRequest(1, i / 6, 1, 0, false, true, null, "1 run"));
        }

        BallResponse inningsTwoBall = ballService.createSimulatedBall(
                "demo", 20, s -> new CreateBallRequest(s.innings(), s.overNumber(), 2, 0, false, true, null, "Two")
        );
        assertEquals(121L, inningsTwoBall.seq());
        assertEquals(2, inningsTwoBall.innings());
        assertEquals(0, inningsTwoBall.overNumber());

        Match match = matchRepository.findById("demo").orElseThrow();
        assertEquals(1, match.getCurrentCycle());
        assertEquals(2, match.getCurrentInnings());
        assertEquals(2, match.getTotalRuns());
        assertEquals(1, match.getLegalBalls());
    }

    @Test
    void concurrentStartCallsScheduleSingleTaskAndStopHaltsTicks() throws Exception {
        int callers = 10;
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        CountDownLatch startLatch = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();

        for (int i = 0; i < callers; i++) {
            results.add(pool.submit(() -> {
                startLatch.await();
                return simulatorService.start();
            }));
        }
        startLatch.countDown();

        int startedCount = 0;
        for (Future<Boolean> f : results) {
            if (f.get(5, TimeUnit.SECONDS)) {
                startedCount++;
            }
        }
        pool.shutdownNow();

        assertEquals(1, startedCount, "Exactly one concurrent start() call may start the scheduler");
        assertTrue(simulatorService.isRunning());

        // Let scheduler produce multiple balls at 100ms configured test interval
        long deadline = System.currentTimeMillis() + 3000;
        while (ballService.getLatestSeq("demo") < 4 && System.currentTimeMillis() < deadline) {
            Thread.sleep(25);
        }
        assertTrue(ballService.getLatestSeq("demo") >= 4, "Expected at least 4 simulated balls");

        assertTrue(simulatorService.stop());
        assertFalse(simulatorService.isRunning());
        Thread.sleep(150);
        long countAfterStop = ballService.getLatestSeq("demo");
        Thread.sleep(250);
        assertEquals(countAfterStop, ballService.getLatestSeq("demo"), "No new balls after stop()");

        // Verify persisted seqs are strictly 1..N with zero gaps or duplicates
        List<Ball> persisted = ballRepository.findByMatchIdOrderBySeqAsc("demo");
        for (int i = 0; i < persisted.size(); i++) {
            assertEquals(i + 1L, persisted.get(i).getSeq());
        }
    }

    @Test
    void transientTickFailureDoesNotTerminateScheduler() throws Exception {
        AtomicInteger attempts = new AtomicInteger(0);
        CountDownLatch recovered = new CountDownLatch(1);

        simulatorService.setTickOverrideForTests(() -> {
            int n = attempts.incrementAndGet();
            if (n <= 2) {
                throw new RuntimeException("Simulated transient DB error #" + n);
            }
            recovered.countDown();
        });

        assertTrue(simulatorService.start());
        assertTrue(recovered.await(3, TimeUnit.SECONDS), "Scheduler must recover after transient errors");
        assertTrue(simulatorService.isRunning());
        simulatorService.stop();
    }

    @Test
    void stopWaitsForInFlightTickPreventsPostStopWritesAndAllowsRestart() throws Exception {
        CountDownLatch tickEntered = new CountDownLatch(1);
        CountDownLatch allowTickToFinish = new CountDownLatch(1);
        AtomicInteger executedTicks = new AtomicInteger(0);

        simulatorService.setTickOverrideForTests(() -> {
            int n = executedTicks.incrementAndGet();
            if (n == 1) {
                tickEntered.countDown();
                try {
                    if (!allowTickToFinish.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Timed out waiting to release blocked tick");
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Blocked tick interrupted", ex);
                }
            }
            // Perform a real DB write at the end of the in-flight tick
            simulatorService.step();
        });

        assertTrue(simulatorService.start());
        assertTrue(tickEntered.await(3, TimeUnit.SECONDS), "Active tick must enter execution");
        assertTrue(simulatorService.isTickInProgress());

        ExecutorService stopExecutor = Executors.newSingleThreadExecutor();
        Future<Boolean> stopFuture = stopExecutor.submit(simulatorService::stop);

        // Give stop() plenty of time; it MUST stay blocked while the active tick has not finished
        assertThrows(TimeoutException.class, () -> stopFuture.get(300, TimeUnit.MILLISECONDS));
        assertFalse(stopFuture.isDone(), "stop() must not return before in-flight tick completes");

        // Release the in-flight tick so it finishes its DB write + commit
        allowTickToFinish.countDown();

        assertTrue(stopFuture.get(5, TimeUnit.SECONDS), "stop() should complete after active tick finishes");
        stopExecutor.shutdownNow();

        assertFalse(simulatorService.isRunning());
        assertFalse(simulatorService.isTickInProgress());

        // Immediately upon stop() returning, the in-flight ball & Match summary must already be committed & consistent
        long seqAtStop = ballService.getLatestSeq("demo");
        assertEquals(1L, seqAtStop);
        Match atStop = matchRepository.findById("demo").orElseThrow();
        Ball onlyBall = ballRepository.findByMatchIdOrderBySeqAsc("demo").get(0);
        assertEquals(onlyBall.getTotalRuns(), atStop.getTotalRuns());
        assertEquals(onlyBall.isLegalDelivery() ? 1 : 0, atStop.getLegalBalls());
        assertEquals(onlyBall.isWicket() ? 1 : 0, atStop.getWickets());

        // Verify NO additional balls are written after stop() returned (interval is 100ms)
        Thread.sleep(300);
        assertEquals(seqAtStop, ballService.getLatestSeq("demo"), "No balls may be created after stop()");
        assertEquals(1, executedTicks.get());

        // Verify restarting works cleanly and continues seq from 2
        simulatorService.setTickOverrideForTests(null);
        assertTrue(simulatorService.start());
        long deadline = System.currentTimeMillis() + 3000;
        while (ballService.getLatestSeq("demo") < 3 && System.currentTimeMillis() < deadline) {
            Thread.sleep(25);
        }
        assertTrue(ballService.getLatestSeq("demo") >= 3, "Restarted simulator must continue generating balls");
        assertTrue(simulatorService.stop());
        assertFalse(simulatorService.isTickInProgress());
    }

    @Test
    void manualBallWritesConcurrentWithSimulatorStayConsistent() throws Exception {
        // Use a deterministic wide-only generator via createSimulatedBall indirectly?
        // Here start simulator stepping? Since normal/wicket balls can change overNumber,
        // verify concurrent createSimulatedBall + createBall WIDE calls inside thread pool!
        int simCalls = 8;
        int manualCalls = 8;
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch startLatch = new CountDownLatch(1);
        List<Future<Long>> futures = new ArrayList<>();

        for (int i = 0; i < simCalls; i++) {
            futures.add(pool.submit(() -> {
                startLatch.await();
                return ballService.createSimulatedBall(
                        "demo", 20,
                        s -> new CreateBallRequest(s.innings(), s.overNumber(), 0, 1, false, false, "WIDE", "Sim wide")
                ).seq();
            }));
        }
        for (int i = 0; i < manualCalls; i++) {
            futures.add(pool.submit(() -> {
                startLatch.await();
                return ballService.createBall(
                        "demo",
                        new CreateBallRequest(1, 0, 0, 1, false, false, "WIDE", "Manual wide")
                ).seq();
            }));
        }

        startLatch.countDown();
        List<Long> seqs = new ArrayList<>();
        for (Future<Long> f : futures) {
            seqs.add(f.get(10, TimeUnit.SECONDS));
        }
        pool.shutdownNow();

        Set<Long> unique = seqs.stream().collect(Collectors.toSet());
        assertEquals(simCalls + manualCalls, unique.size());
        assertEquals(1L, unique.stream().min(Long::compareTo).orElseThrow());
        assertEquals((long) (simCalls + manualCalls), unique.stream().max(Long::compareTo).orElseThrow());

        Match demo = matchRepository.findById("demo").orElseThrow();
        assertEquals(simCalls + manualCalls, demo.getTotalRuns());
        assertEquals(0, demo.getLegalBalls());
    }

    @Test
    void holdsCompletedCycleForFiveSecondDelayWithoutBlockingAndPreventsDuplicateRollover() {
        Instant base = Instant.now();
        MutableSimClock simClock = new MutableSimClock(base);
        simulatorService.setClockForTests(simClock);
        simulatorService.setCycleTransitionDelayMsForTests(5000L);
        simulatorService.resetTransitionStateForTests();

        // Seed innings 1 (3 runs, 10 wickets -> target 4), then win innings 2 on ball 0.1
        ballService.createBall("demo", new CreateBallRequest(1, 0, 3, 0, false, true, null, "3"));
        for (int i = 0; i < 10; i++) {
            ballService.createBall("demo", new CreateBallRequest(1, (1 + i) / 6, 0, 0, true, true, null, "W"));
        }
        ballService.createBall("demo", new CreateBallRequest(2, 0, 4, 0, false, true, null, "Winning FOUR"));
        long decidingSeq = ballService.getLatestSeq("demo");
        assertEquals(12L, decidingSeq);
        assertEquals(1, resultRepository.count());

        // Immediate tick at t=0 enters the 5s non-blocking transition wait (no rollover, no sleep)
        long startNanos = System.nanoTime();
        simulatorService.executeScheduledTickForTests();
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        assertTrue(elapsedMs < 1000L, "Transition hold must not block scheduler thread with Thread.sleep");
        assertTrue(simulatorService.isTransitionPending());
        assertEquals(decidingSeq, ballService.getLatestSeq("demo"));
        assertEquals(1, matchRepository.findById("demo").orElseThrow().getCurrentCycle());

        // At t=2500ms and t=4999ms: still holding, no rollover, status exposes transitionPending=true
        simClock.set(base.plusMillis(2500));
        simulatorService.executeScheduledTickForTests();
        assertEquals(decidingSeq, ballService.getLatestSeq("demo"));
        assertEquals(Boolean.TRUE, simulatorService.buildStatus("demo", "status", null).get("transitionPending"));

        // Stop during transition returns cleanly without rolling over or writing any balls
        simulatorService.stop();
        assertEquals(decidingSeq, ballService.getLatestSeq("demo"));

        simClock.set(base.plusMillis(4999));
        simulatorService.executeScheduledTickForTests();
        assertEquals(decidingSeq, ballService.getLatestSeq("demo"));

        // At t=5000ms: delay elapsed -> rolls over cleanly to cycle 2 with global seq=13
        simClock.set(base.plusMillis(5000));
        simulatorService.executeScheduledTickForTests();
        assertFalse(simulatorService.isTransitionPending());
        assertEquals(13L, ballService.getLatestSeq("demo"));
        Match cycle2 = matchRepository.findById("demo").orElseThrow();
        assertEquals(2, cycle2.getCurrentCycle());
        assertEquals(1, cycle2.getCurrentInnings());
        assertEquals(1, resultRepository.count());
    }

    @Test
    void manualStepBypassesTransitionDelayAndClearsGate() {
        Instant base = Instant.now();
        MutableSimClock simClock = new MutableSimClock(base);
        simulatorService.setClockForTests(simClock);
        simulatorService.setCycleTransitionDelayMsForTests(5000L);
        simulatorService.resetTransitionStateForTests();

        ballService.createBall("demo", new CreateBallRequest(1, 0, 3, 0, false, true, null, "3"));
        for (int i = 0; i < 10; i++) {
            ballService.createBall("demo", new CreateBallRequest(1, (1 + i) / 6, 0, 0, true, true, null, "W"));
        }
        ballService.createBall("demo", new CreateBallRequest(2, 0, 4, 0, false, true, null, "Winning FOUR"));

        // Start hold at t=0
        simulatorService.executeScheduledTickForTests();
        assertTrue(simulatorService.isTransitionPending());

        // Explicit admin manual step immediately advances to cycle 2 and clears transition gate
        BallResponse opener = simulatorService.step();
        assertEquals(2, opener.cycle());
        assertEquals(13L, opener.seq());
        assertFalse(simulatorService.isTransitionPending());
    }

    static class MutableSimClock extends Clock {
        private volatile Instant now;
        MutableSimClock(Instant now) { this.now = now; }
        void set(Instant next) { this.now = next; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private void saveRawBall(String matchId, long seq, int cycle, int innings, int over,
                             int batterRuns, int extraRuns, boolean wicket, boolean legal) {
        Ball b = new Ball();
        b.setMatchId(matchId);
        b.setSeq(seq);
        b.setCycle(cycle);
        b.setInnings(innings);
        b.setOverNumber(over);
        b.setBatterRuns(batterRuns);
        b.setExtraRuns(extraRuns);
        b.setTotalRuns(batterRuns + extraRuns);
        b.setWicket(wicket);
        b.setLegalDelivery(legal);
        b.setCommentary("legacy");
        ballRepository.save(b);
    }
}
