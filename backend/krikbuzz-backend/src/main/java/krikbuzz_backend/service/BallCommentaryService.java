package krikbuzz_backend.service;

import jakarta.annotation.PreDestroy;
import krikbuzz_backend.commentary.CommentaryContext;
import krikbuzz_backend.commentary.CommentaryGenerationException;
import krikbuzz_backend.commentary.CommentaryResult;
import krikbuzz_backend.commentary.FallbackCommentaryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Asynchronous, non-blocking orchestrator for AI ball-by-ball commentary.
 *
 * Guarantees:
 * - Dedicated bounded ThreadPoolExecutor (core=1, max=2, queue=20) with daemon threads.
 * - Saturated queues discard tasks with a safe warning log; NEVER runs AI calls on the caller thread.
 * - No database transaction is held open during external Gemini/Groq HTTP calls.
 * - Enforces idempotent DB claiming with lease expiry and bounded attempts.
 */
@Service
public class BallCommentaryService {

    private static final Logger log = LoggerFactory.getLogger(BallCommentaryService.class);

    public static final int CORE_POOL_SIZE = 1;
    public static final int MAX_POOL_SIZE = 2;
    public static final int QUEUE_CAPACITY = 20;

    private final BallCommentaryPersistenceService persistenceService;
    private final FallbackCommentaryService commentaryService;
    private final boolean enabled;
    private final long minIntervalMs;
    private final Duration staleLease;
    private final int maxAttempts;
    private final ThreadPoolExecutor executor;
    private final AtomicLong lastSubmittedNanos = new AtomicLong(0L);

    @Autowired
    public BallCommentaryService(
            BallCommentaryPersistenceService persistenceService,
            FallbackCommentaryService commentaryService,
            @Value("${app.commentary.enabled:false}") boolean enabled,
            @Value("${app.commentary.min-interval-ms:0}") long minIntervalMs,
            @Value("${app.commentary.stale-lease-seconds:30}") long staleLeaseSeconds,
            @Value("${app.commentary.max-attempts:2}") int maxAttempts) {
        this(
                persistenceService,
                commentaryService,
                enabled,
                minIntervalMs,
                staleLeaseSeconds,
                maxAttempts,
                CORE_POOL_SIZE,
                MAX_POOL_SIZE,
                QUEUE_CAPACITY
        );
    }

    public BallCommentaryService(
            BallCommentaryPersistenceService persistenceService,
            FallbackCommentaryService commentaryService,
            boolean enabled,
            long minIntervalMs,
            long staleLeaseSeconds,
            int maxAttempts,
            int corePoolSize,
            int maxPoolSize,
            int queueCapacity) {
        this.persistenceService = persistenceService;
        this.commentaryService = commentaryService;
        this.enabled = enabled;
        this.minIntervalMs = Math.max(0L, minIntervalMs);
        this.staleLease = Duration.ofSeconds(Math.max(10L, staleLeaseSeconds));
        this.maxAttempts = Math.max(1, maxAttempts);

        AtomicInteger threadIndex = new AtomicInteger(1);
        RejectedExecutionHandler discardAndLog = (runnable, pool) ->
                log.warn("Commentary task discarded: executor queue full (queueCapacity={}, activeCount={})",
                        queueCapacity, pool.getActiveCount());

        this.executor = new ThreadPoolExecutor(
                Math.max(1, corePoolSize),
                Math.max(1, maxPoolSize),
                60L,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(Math.max(1, queueCapacity)),
                r -> {
                    Thread t = new Thread(r, "commentary-worker-" + threadIndex.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                },
                discardAndLog
        );

        log.info("AI commentary pipeline initialized (enabled={}, minIntervalMs={}, staleLeaseSec={}, maxAttempts={}, pool={}/{}, queue={}).",
                this.enabled, this.minIntervalMs, this.staleLease.toSeconds(), this.maxAttempts,
                corePoolSize, maxPoolSize, queueCapacity);
    }

    public boolean isEnabled() {
        return enabled;
    }

    public boolean submitAsync(CommentaryContext context) {
        if (context == null || !enabled || !commentaryService.hasConfiguredProvider()) {
            return false;
        }
        if (!acquireRateGate()) {
            log.debug("Commentary task skipped by min-interval throttle: matchId={} seq={}",
                    context.matchId(), context.seq());
            return false;
        }
        try {
            executor.execute(() -> process(context));
            return true;
        } catch (RuntimeException ex) {
            log.warn("Commentary task submission rejected: matchId={} seq={} reason={}",
                    context.matchId(), context.seq(), ex.getClass().getSimpleName());
            return false;
        }
    }

    public void process(CommentaryContext context) {
        if (context == null) {
            return;
        }
        boolean claimed;
        try {
            claimed = persistenceService.claimForGeneration(context, maxAttempts, staleLease);
        } catch (Exception ex) {
            log.warn("Commentary claim failed: matchId={} seq={} errorType={}",
                    context.matchId(), context.seq(), ex.getClass().getSimpleName());
            return;
        }
        if (!claimed) {
            log.debug("Commentary skipped (already claimed, completed, or exhausted): matchId={} seq={}",
                    context.matchId(), context.seq());
            return;
        }

        try {
            CommentaryResult result = commentaryService.generate(context);
            persistenceService.markCompleted(context.matchId(), context.seq(), result);
        } catch (CommentaryGenerationException ex) {
            log.warn("Commentary generation unavailable: matchId={} seq={} reason=provider_failed",
                    context.matchId(), context.seq());
            safeMarkFailed(context.matchId(), context.seq());
        } catch (Exception ex) {
            log.warn("Commentary generation unexpected error: matchId={} seq={} errorType={}",
                    context.matchId(), context.seq(), ex.getClass().getSimpleName());
            safeMarkFailed(context.matchId(), context.seq());
        }
    }

    private void safeMarkFailed(String matchId, long seq) {
        try {
            persistenceService.markFailed(matchId, seq);
        } catch (Exception ex) {
            log.warn("Failed to mark commentary FAILED: matchId={} seq={} errorType={}",
                    matchId, seq, ex.getClass().getSimpleName());
        }
    }

    private boolean acquireRateGate() {
        if (minIntervalMs <= 0L) {
            return true;
        }
        long minIntervalNanos = TimeUnit.MILLISECONDS.toNanos(minIntervalMs);
        while (true) {
            long prev = lastSubmittedNanos.get();
            long now = System.nanoTime();
            if (prev != 0L && (now - prev) < minIntervalNanos) {
                return false;
            }
            if (lastSubmittedNanos.compareAndSet(prev, now)) {
                return true;
            }
        }
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
        try {
            executor.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        log.info("AI commentary executor shut down cleanly.");
    }
}
