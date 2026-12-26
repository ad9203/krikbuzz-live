package krikbuzz_backend.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;
import krikbuzz_backend.controller.AuthController;
import krikbuzz_backend.dto.LoginRequest;
import krikbuzz_backend.service.AuthService;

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
import static org.mockito.Mockito.*;

class AuthRateLimiterTest {

    static class MutableClock extends Clock {
        private volatile Instant now;
        MutableClock(Instant now) { this.now = now; }
        void advance(Duration d) { this.now = this.now.plus(d); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    @Test
    void enforcesWindowLimitSeparatesActionsRecoversOnExpiryAndBoundsMemory() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-25T14:00:00Z"));
        AuthRateLimiter limiter = new AuthRateLimiter(3, Duration.ofSeconds(60), 4, clock);

        // Normal requests allowed up to cap; 4th rejected
        assertTrue(limiter.tryAcquire("login", "1.2.3.4"));
        assertTrue(limiter.tryAcquire("login", "1.2.3.4"));
        assertTrue(limiter.tryAcquire("login", "1.2.3.4"));
        assertFalse(limiter.tryAcquire("login", "1.2.3.4"));

        // Separate scope ("signup") unaffected by "login" limit
        assertTrue(limiter.tryAcquire("signup", "1.2.3.4"));

        // Advance past window -> login allowed again
        clock.advance(Duration.ofSeconds(61));
        assertTrue(limiter.tryAcquire("login", "1.2.3.4"));

        // Bounded key cap prevents unbounded memory growth
        for (int i = 0; i < 15; i++) {
            limiter.tryAcquire("login", "10.0.0." + i);
        }
        assertTrue(limiter.trackedKeyCount() <= 4);
    }

    @Test
    void concurrentBurstAllowsOnlyConfiguredLimit() throws Exception {
        AuthRateLimiter limiter = new AuthRateLimiter(5, Duration.ofSeconds(60), 100, Clock.systemUTC());
        int threads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger allowed = new AtomicInteger(0);

        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                try { start.await(); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                if (limiter.tryAcquire("login", "9.9.9.9")) {
                    allowed.incrementAndGet();
                }
            }));
        }
        start.countDown();
        for (Future<?> f : futures) {
            f.get(5, TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        assertEquals(5, allowed.get());
    }

    @Test
    void authControllerIgnoresSpoofedForwardedHeaderAndReturns429() {
        AuthService authService = mock(AuthService.class);
        AuthRateLimiter limiter = new AuthRateLimiter(1, Duration.ofSeconds(60), 100, Clock.systemUTC());
        AuthController controller = new AuthController(authService, limiter);

        MockHttpServletRequest req1 = new MockHttpServletRequest();
        req1.setRemoteAddr("203.0.113.10");
        req1.addHeader("X-Forwarded-For", "198.51.100.1");
        controller.login(new LoginRequest("user@example.com", "pw"), req1);

        // Changing X-Forwarded-For must NOT bypass remoteAddr rate limiting
        MockHttpServletRequest req2 = new MockHttpServletRequest();
        req2.setRemoteAddr("203.0.113.10");
        req2.addHeader("X-Forwarded-For", "198.51.100.2");
        ResponseStatusException ex = assertThrows(
                ResponseStatusException.class,
                () -> controller.login(new LoginRequest("user@example.com", "pw"), req2)
        );
        assertEquals(429, ex.getStatusCode().value());
        assertFalse(String.valueOf(ex.getReason()).contains("user@example.com"));
        verify(authService, times(1)).login(any());
    }
}
