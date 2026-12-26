package krikbuzz_backend.service;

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

class ChatRateLimiterTest {

    @Test
    void enforcesFiveMessagesPerTenSecondRollingWindowAndIsolatesUsers() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-24T12:00:00Z"));
        ChatRateLimiter limiter = new ChatRateLimiter(5, Duration.ofSeconds(10), clock);

        // User 1 sends 5 allowed messages at t=0, 1, 2, 3, 4
        for (int i = 0; i < 5; i++) {
            clock.set(Instant.parse("2026-12-24T12:00:0" + i + "Z"));
            ChatRateLimiter.AcquireResult result = limiter.acquire(1L);
            assertTrue(result.allowed(), "Attempt " + (i + 1) + " should be allowed");
            assertEquals(i + 1, result.windowCount());
            assertEquals(5, result.maxMessages());
        }

        // 6th at t=9s is rejected with full windowCount=5
        clock.set(Instant.parse("2026-12-24T12:00:09Z"));
        ChatRateLimiter.AcquireResult rejected = limiter.acquire(1L);
        assertFalse(rejected.allowed());
        assertEquals(5, rejected.windowCount());
        assertEquals(5, rejected.maxMessages());

        // User 2 is unaffected (isolated bucket)
        assertTrue(limiter.tryAcquire(2L));

        // At t=10s, the t=0s slot expires -> 1 new message allowed, next rejected
        clock.set(Instant.parse("2026-12-24T12:00:10Z"));
        assertTrue(limiter.tryAcquire(1L));
        assertFalse(limiter.tryAcquire(1L));

        // At t=15s, t=1..4 have expired while t=10s is still inside the 10s window -> 4 allowed, 5th blocked
        clock.set(Instant.parse("2026-12-24T12:00:15Z"));
        for (int i = 0; i < 4; i++) {
            assertTrue(limiter.tryAcquire(1L));
        }
        assertFalse(limiter.tryAcquire(1L));

        // At t=26s, every earlier slot has expired -> full 5 allowed again
        clock.set(Instant.parse("2026-12-24T12:00:26Z"));
        for (int i = 0; i < 5; i++) {
            assertTrue(limiter.tryAcquire(1L));
        }
        assertFalse(limiter.tryAcquire(1L));
    }

    @Test
    void concurrentBurstAllowsAtMostFiveRequests() throws Exception {
        Clock fixed = Clock.fixed(Instant.parse("2026-12-24T12:00:00Z"), ZoneOffset.UTC);
        ChatRateLimiter limiter = new ChatRateLimiter(5, Duration.ofSeconds(10), fixed);

        int threads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger allowed = new AtomicInteger(0);

        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    if (limiter.tryAcquire(42L)) {
                        allowed.incrementAndGet();
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }));
        }

        assertTrue(ready.await(5, TimeUnit.SECONDS));
        start.countDown();
        for (Future<?> f : futures) {
            f.get(5, TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        assertEquals(5, allowed.get());
    }

    private static class MutableClock extends Clock {
        private volatile Instant instant;

        MutableClock(Instant instant) {
            this.instant = instant;
        }

        void set(Instant instant) {
            this.instant = instant;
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
}
