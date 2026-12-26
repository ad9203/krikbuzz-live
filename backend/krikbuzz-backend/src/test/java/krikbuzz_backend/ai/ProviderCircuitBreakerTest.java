package krikbuzz_backend.ai;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ProviderCircuitBreakerTest {

    static class MutableClock extends Clock {
        private volatile Instant instant;
        MutableClock(Instant instant) { this.instant = instant; }
        void advance(Duration d) { this.instant = this.instant.plus(d); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return instant; }
    }

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-26T08:00:00Z"));

    @Test
    void startsClosedAndRemainsClosedAfterSingleFailure() {
        ProviderCircuitBreaker cb = new ProviderCircuitBreaker("gemini", "chat_moderation", 2, Duration.ofSeconds(30), clock);
        assertEquals(ProviderCircuitBreaker.State.CLOSED, cb.getState());
        assertTrue(cb.allowRequest());

        cb.recordFailure("timeout");
        assertEquals(ProviderCircuitBreaker.State.CLOSED, cb.getState());
        assertEquals(1, cb.getConsecutiveFailures());
        assertTrue(cb.allowRequest());
    }

    @Test
    void opensAtThresholdAndSkipsRequestsUntilCooldownElapses() {
        ProviderCircuitBreaker cb = new ProviderCircuitBreaker("gemini", "chat_moderation", 2, Duration.ofSeconds(30), clock);
        cb.recordFailure("503");
        cb.recordFailure("timeout");

        assertEquals(ProviderCircuitBreaker.State.OPEN, cb.getState());
        assertFalse(cb.allowRequest());

        clock.advance(Duration.ofSeconds(29));
        assertFalse(cb.allowRequest());
        assertEquals(ProviderCircuitBreaker.State.OPEN, cb.getState());
    }

    @Test
    void transitionsToHalfOpenAfterCooldownAndClosesOnSuccess() {
        ProviderCircuitBreaker cb = new ProviderCircuitBreaker("gemini", "ask", 2, Duration.ofSeconds(30), clock);
        cb.recordFailure("503");
        cb.recordFailure("503");
        assertEquals(ProviderCircuitBreaker.State.OPEN, cb.getState());

        clock.advance(Duration.ofSeconds(30));
        assertTrue(cb.allowRequest());
        assertEquals(ProviderCircuitBreaker.State.HALF_OPEN, cb.getState());

        cb.recordSuccess();
        assertEquals(ProviderCircuitBreaker.State.CLOSED, cb.getState());
        assertEquals(0, cb.getConsecutiveFailures());
        assertTrue(cb.allowRequest());
    }

    @Test
    void reopensImmediatelyWhenHalfOpenProbeFails() {
        ProviderCircuitBreaker cb = new ProviderCircuitBreaker("groq", "ask", 2, Duration.ofSeconds(30), clock);
        cb.recordFailure("timeout");
        cb.recordFailure("timeout");

        clock.advance(Duration.ofSeconds(30));
        assertTrue(cb.allowRequest());
        assertEquals(ProviderCircuitBreaker.State.HALF_OPEN, cb.getState());

        cb.recordFailure("503");
        assertEquals(ProviderCircuitBreaker.State.OPEN, cb.getState());
        assertFalse(cb.allowRequest());

        // Requires a fresh cooldown before probing again
        clock.advance(Duration.ofSeconds(29));
        assertFalse(cb.allowRequest());
        clock.advance(Duration.ofSeconds(1));
        assertTrue(cb.allowRequest());
        assertEquals(ProviderCircuitBreaker.State.HALF_OPEN, cb.getState());
    }

    @Test
    void allowsStrictlyOneHalfOpenProbeUnderConcurrency() throws Exception {
        ProviderCircuitBreaker cb = new ProviderCircuitBreaker("gemini", "chat_moderation", 2, Duration.ofSeconds(30), clock);
        cb.recordFailure("503");
        cb.recordFailure("503");
        clock.advance(Duration.ofSeconds(30));

        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger permitted = new AtomicInteger(0);
        List<Future<?>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                try {
                    go.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                if (cb.allowRequest()) {
                    permitted.incrementAndGet();
                }
            }));
        }

        assertTrue(ready.await(5, TimeUnit.SECONDS));
        go.countDown();
        for (Future<?> f : futures) {
            f.get(5, TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        assertEquals(1, permitted.get(), "Strictly one HALF_OPEN probe must be allowed under concurrency");
        assertEquals(ProviderCircuitBreaker.State.HALF_OPEN, cb.getState());
    }

    @Test
    void successResetsConsecutiveFailureCounter() {
        ProviderCircuitBreaker cb = new ProviderCircuitBreaker("gemini", "chat_moderation", 2, Duration.ofSeconds(30), clock);
        cb.recordFailure("timeout");
        assertEquals(1, cb.getConsecutiveFailures());

        cb.recordSuccess();
        assertEquals(0, cb.getConsecutiveFailures());
        assertEquals(ProviderCircuitBreaker.State.CLOSED, cb.getState());

        // One more failure must not open because counter was reset
        cb.recordFailure("503");
        assertEquals(ProviderCircuitBreaker.State.CLOSED, cb.getState());
        assertEquals(1, cb.getConsecutiveFailures());
    }

    @Test
    void independentBreakersDoNotAffectEachOther() {
        ProviderCircuitBreaker geminiMod = new ProviderCircuitBreaker("gemini", "chat_moderation", 2, Duration.ofSeconds(30), clock);
        ProviderCircuitBreaker groqMod = new ProviderCircuitBreaker("groq", "chat_moderation", 2, Duration.ofSeconds(30), clock);
        ProviderCircuitBreaker geminiAsk = new ProviderCircuitBreaker("gemini", "ask", 2, Duration.ofSeconds(30), clock);
        ProviderCircuitBreaker groqAsk = new ProviderCircuitBreaker("groq", "ask", 2, Duration.ofSeconds(30), clock);

        geminiMod.recordFailure("503");
        geminiMod.recordFailure("503");

        assertEquals(ProviderCircuitBreaker.State.OPEN, geminiMod.getState());
        assertEquals(ProviderCircuitBreaker.State.CLOSED, groqMod.getState());
        assertEquals(ProviderCircuitBreaker.State.CLOSED, geminiAsk.getState());
        assertEquals(ProviderCircuitBreaker.State.CLOSED, groqAsk.getState());
        assertTrue(groqMod.allowRequest());
        assertTrue(geminiAsk.allowRequest());
        assertTrue(groqAsk.allowRequest());
    }
}
