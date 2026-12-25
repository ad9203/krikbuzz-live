package krikbuzz_backend.simulator;

import jakarta.annotation.PreDestroy;
import krikbuzz_backend.dto.BallResponse;
import krikbuzz_backend.entity.Match;
import krikbuzz_backend.entity.MatchCycleResult;
import krikbuzz_backend.repository.MatchCycleResultRepository;
import krikbuzz_backend.repository.MatchRepository;
import krikbuzz_backend.service.BallScoringRules;
import krikbuzz_backend.service.BallService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Single-threaded lifecycle-safe scheduler for the always-live demo match.
 *
 * Stop semantics:
 * - stop() sets stopRequested=true, cancels future scheduled executions, and waits
 *   until any currently executing tick finishes and commits before returning.
 * - lifecycleLock serializes start()/stop() while tickMonitor coordinates only the
 *   tickInProgress/stopRequested state, avoiding deadlocks.
 *
 * Limitations:
 * - Single-instance in-memory scheduling guard (no Redis/distributed lock).
 * - Uses scheduleAtFixedRate on one thread so ticks never overlap; under DB outages
 *   or slow DB writes, actual delivery cadence degrades gracefully instead of piling up.
 */
@Service
public class DemoSimulatorService {

    private static final Logger log = LoggerFactory.getLogger(DemoSimulatorService.class);

    private final BallService ballService;
    private final MatchRepository matchRepository;
    private final MatchCycleResultRepository matchCycleResultRepository;
    private final BallEventGenerator generator;
    private final String demoMatchId;
    private final long intervalMs;
    private final int oversPerInnings;
    private final boolean enabled;
    private volatile long cycleTransitionDelayMs;
    private volatile Clock clock = Clock.systemUTC();

    private final ScheduledExecutorService executor;
    private final Object lifecycleLock = new Object();
    private final Object tickMonitor = new Object();

    private final AtomicReference<ScheduledFuture<?>> scheduledTask = new AtomicReference<>();
    private final AtomicReference<Thread> simulatorThread = new AtomicReference<>();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicLong generatedCount = new AtomicLong(0);
    private final AtomicLong errorCount = new AtomicLong(0);
    private final AtomicLong nextCycleAllowedAtMs = new AtomicLong(0L);
    private final AtomicInteger transitionPendingCycle = new AtomicInteger(0);
    private final AtomicReference<Instant> lastTickAt = new AtomicReference<>();
    private final AtomicReference<String> lastError = new AtomicReference<>();
    private final AtomicReference<Runnable> tickOverrideForTests = new AtomicReference<>();

    // Guarded by tickMonitor
    private boolean stopRequested = false;
    private boolean tickInProgress = false;

    @Autowired
    public DemoSimulatorService(
            BallService ballService,
            MatchRepository matchRepository,
            MatchCycleResultRepository matchCycleResultRepository,
            BallEventGenerator generator,
            @Value("${app.simulator.match-id:demo}") String demoMatchId,
            @Value("${app.simulator.interval-ms:2500}") long intervalMs,
            @Value("${app.simulator.overs-per-innings:20}") int oversPerInnings,
            @Value("${app.simulator.enabled:true}") boolean enabled,
            @Value("${app.simulator.cycle-transition-delay-ms:5000}") long cycleTransitionDelayMs) {
        this.ballService = ballService;
        this.matchRepository = matchRepository;
        this.matchCycleResultRepository = matchCycleResultRepository;
        this.generator = generator;
        this.demoMatchId = demoMatchId;
        this.intervalMs = Math.max(50L, intervalMs);
        this.oversPerInnings = Math.max(1, oversPerInnings);
        this.enabled = enabled;
        this.cycleTransitionDelayMs = Math.max(0L, cycleTransitionDelayMs);
        this.executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "demo-match-simulator");
            t.setDaemon(true);
            simulatorThread.set(t);
            return t;
        });
    }

    public String getDemoMatchId() {
        return demoMatchId;
    }

    public long getIntervalMs() {
        return intervalMs;
    }

    public boolean isRunning() {
        ScheduledFuture<?> future = scheduledTask.get();
        return running.get() && future != null && !future.isCancelled() && !future.isDone();
    }

    public boolean isTickInProgress() {
        synchronized (tickMonitor) {
            return tickInProgress;
        }
    }

    public boolean start() {
        synchronized (lifecycleLock) {
            if (!enabled) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Simulator is disabled via configuration");
            }
            if (isRunning()) {
                return false;
            }
            if (!matchRepository.existsById(demoMatchId)) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Demo match not found: " + demoMatchId);
            }

            synchronized (tickMonitor) {
                waitForActiveTickLocked();
                stopRequested = false;
            }

            ScheduledFuture<?> future = executor.scheduleAtFixedRate(
                    this::safeTick,
                    0L,
                    intervalMs,
                    TimeUnit.MILLISECONDS
            );
            scheduledTask.set(future);
            running.set(true);
            log.info("Demo match simulator started for match '{}' (interval={} ms, oversPerInnings={}).",
                    demoMatchId, intervalMs, oversPerInnings);
            return true;
        }
    }

    public boolean stop() {
        synchronized (lifecycleLock) {
            ScheduledFuture<?> future = scheduledTask.getAndSet(null);
            boolean wasRunning = running.getAndSet(false);

            synchronized (tickMonitor) {
                stopRequested = true;
                if (future != null) {
                    future.cancel(false);
                }
                waitForActiveTickLocked();
            }

            if (future != null || wasRunning) {
                log.info("Demo match simulator stopped cleanly for match '{}' (no tick in progress).", demoMatchId);
                return true;
            }
            return false;
        }
    }

    /**
     * Generates and persists a single simulated ball synchronously.
     * Manual step intentionally bypasses the automatic cycle-transition cooldown
     * so operators can advance immediately when desired.
     */
    public BallResponse step() {
        BallResponse response = ballService.createSimulatedBall(
                demoMatchId,
                oversPerInnings,
                state -> generator.nextDelivery(state.innings(), state.overNumber())
        );
        generatedCount.incrementAndGet();
        lastTickAt.set(clock.instant());
        lastError.set(null);
        // If step() rolled over into a new cycle or completed the active cycle, update transition gate.
        refreshTransitionGateAfterStep(response.cycle());
        return response;
    }

    public boolean isTransitionPending() {
        long deadline = nextCycleAllowedAtMs.get();
        return deadline > 0L && clock.millis() < deadline;
    }

    public long getCycleTransitionDelayMs() {
        return cycleTransitionDelayMs;
    }

    public Map<String, Object> buildStatus(String matchId, String action, BallResponse lastBall) {
        Match match = matchRepository.findById(matchId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Match not found"));

        int totalRuns = match.getTotalRuns() != null ? match.getTotalRuns() : 0;
        int wickets = match.getWickets() != null ? match.getWickets() : 0;
        int legalBalls = match.getLegalBalls() != null ? match.getLegalBalls() : 0;

        long deadline = nextCycleAllowedAtMs.get();
        boolean transitionPending = matchId.equals(demoMatchId) && deadline > 0L && clock.millis() < deadline;

        Map<String, Object> status = new LinkedHashMap<>();
        status.put("matchId", matchId);
        status.put("action", action);
        status.put("enabled", enabled);
        status.put("running", matchId.equals(demoMatchId) && isRunning());
        status.put("tickInProgress", matchId.equals(demoMatchId) && isTickInProgress());
        status.put("transitionPending", transitionPending);
        status.put("nextCycleAt", transitionPending ? Instant.ofEpochMilli(deadline).toString() : null);
        status.put("cycleTransitionDelayMs", cycleTransitionDelayMs);
        status.put("intervalMs", intervalMs);
        status.put("oversPerInnings", oversPerInnings);
        status.put("currentCycle", match.getCurrentCycle());
        status.put("currentInnings", match.getCurrentInnings() != null ? match.getCurrentInnings() : 1);
        status.put("totalRuns", totalRuns);
        status.put("wickets", wickets);
        status.put("legalBalls", legalBalls);
        status.put("overs", BallScoringRules.formatOvers(legalBalls));
        status.put("runRate", BallScoringRules.calculateRunRate(totalRuns, legalBalls));
        status.put("latestSeq", ballService.getLatestSeq(matchId));
        status.put("generatedCount", generatedCount.get());
        status.put("errorCount", errorCount.get());
        status.put("lastTickAt", lastTickAt.get() != null ? lastTickAt.get().toString() : null);
        if (lastError.get() != null) {
            status.put("lastError", lastError.get());
        }
        if (lastBall != null) {
            status.put("lastBall", lastBall);
        }
        return status;
    }

    public void requireDemoMatch(String matchId) {
        if (!matchRepository.existsById(matchId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Match not found");
        }
        if (!demoMatchId.equals(matchId)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Simulator only supports matchId '" + demoMatchId + "'"
            );
        }
    }

    void setTickOverrideForTests(Runnable override) {
        tickOverrideForTests.set(override);
    }

    void setCycleTransitionDelayMsForTests(long delayMs) {
        this.cycleTransitionDelayMs = Math.max(0L, delayMs);
    }

    void setClockForTests(Clock clock) {
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    void resetTransitionStateForTests() {
        nextCycleAllowedAtMs.set(0L);
        transitionPendingCycle.set(0);
    }

    void executeScheduledTickForTests() {
        synchronized (tickMonitor) {
            stopRequested = false;
        }
        safeTick();
    }

    private void safeTick() {
        synchronized (tickMonitor) {
            if (stopRequested) {
                return;
            }
            tickInProgress = true;
        }

        try {
            Runnable override = tickOverrideForTests.get();
            if (override != null) {
                override.run();
                generatedCount.incrementAndGet();
                lastTickAt.set(clock.instant());
                return;
            }

            // Non-blocking transition gate: never sleep the scheduler thread or hold DB locks.
            if (shouldHoldForCycleTransition()) {
                return;
            }

            step();
        } catch (Exception ex) {
            errorCount.incrementAndGet();
            lastError.set(ex.getMessage());
            log.warn("Demo simulator tick failed (scheduler remains active): {}", ex.getMessage());
        } finally {
            synchronized (tickMonitor) {
                tickInProgress = false;
                tickMonitor.notifyAll();
            }
        }
    }

    private boolean shouldHoldForCycleTransition() {
        long delayMs = cycleTransitionDelayMs;
        if (delayMs <= 0L) {
            clearTransitionWait();
            return false;
        }

        long nowMs = clock.millis();
        long deadline = nextCycleAllowedAtMs.get();
        if (deadline > 0L) {
            if (nowMs < deadline) {
                return true;
            }
            clearTransitionWait();
            return false;
        }

        // Restart recovery: if the match is currently sitting on a completed cycle result,
        // wait out only the remaining portion of cycleTransitionDelayMs without sleeping.
        Optional<Match> matchOpt = matchRepository.findById(demoMatchId);
        if (matchOpt.isEmpty()) {
            return false;
        }
        int activeCycle = matchOpt.get().getCurrentCycle();
        Optional<MatchCycleResult> resultOpt = matchCycleResultRepository.findByMatchIdAndCycle(demoMatchId, activeCycle);
        if (resultOpt.isEmpty()) {
            return false;
        }
        Instant completedAt = resultOpt.get().getCompletedAt()
                .atZone(ZoneId.systemDefault())
                .toInstant();
        long elapsedMs = Math.max(0L, Duration.between(completedAt, clock.instant()).toMillis());
        long remainingMs = delayMs - elapsedMs;
        if (remainingMs > 0L) {
            if (transitionPendingCycle.compareAndSet(0, activeCycle)) {
                nextCycleAllowedAtMs.set(nowMs + remainingMs);
            }
            return true;
        }
        return false;
    }

    private void refreshTransitionGateAfterStep(Integer ballCycle) {
        long delayMs = cycleTransitionDelayMs;
        if (delayMs <= 0L || ballCycle == null) {
            clearTransitionWait();
            return;
        }
        int pendingCycle = transitionPendingCycle.get();
        if (pendingCycle > 0 && ballCycle > pendingCycle) {
            // Cycle rollover completed; clear the gate cleanly.
            clearTransitionWait();
            return;
        }
        // Only start the delay once for the cycle whose deciding delivery just committed.
        if (matchCycleResultRepository.existsByMatchIdAndCycle(demoMatchId, ballCycle)) {
            if (transitionPendingCycle.compareAndSet(0, ballCycle) || pendingCycle == ballCycle) {
                nextCycleAllowedAtMs.compareAndSet(0L, clock.millis() + delayMs);
                log.info("Cycle {} completed for match '{}'; holding next cycle for {} ms.",
                        ballCycle, demoMatchId, delayMs);
            }
        }
    }

    private void clearTransitionWait() {
        nextCycleAllowedAtMs.set(0L);
        transitionPendingCycle.set(0);
    }

    private void waitForActiveTickLocked() {
        if (Thread.currentThread() == simulatorThread.get()) {
            return;
        }
        boolean interrupted = false;
        while (tickInProgress) {
            try {
                tickMonitor.wait();
            } catch (InterruptedException ex) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    @PreDestroy
    public void shutdown() {
        stop();
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
        }
    }
}
