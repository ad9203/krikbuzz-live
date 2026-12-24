package krikbuzz_backend.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe rolling-window rate limiter for fan chat messages.
 * Default: maximum 5 messages per 10 seconds per authenticated user.
 */
@Component
public class ChatRateLimiter {

    private final int maxMessages;
    private final Duration window;
    private final Clock clock;
    private final ConcurrentHashMap<Long, Deque<Instant>> buckets = new ConcurrentHashMap<>();

    @Autowired
    public ChatRateLimiter(
            @Value("${app.chat.rate-limit.max-messages:5}") int maxMessages,
            @Value("${app.chat.rate-limit.window-seconds:10}") long windowSeconds) {
        this(maxMessages, Duration.ofSeconds(Math.max(1L, windowSeconds)), Clock.systemUTC());
    }

    public ChatRateLimiter(int maxMessages, Duration window, Clock clock) {
        this.maxMessages = Math.max(1, maxMessages);
        this.window = window;
        this.clock = clock;
    }

    public record AcquireResult(boolean allowed, int windowCount, int maxMessages) {
    }

    /**
     * Checks and records a chat attempt for userId.
     * Returns true if allowed within the rolling window, false if rate-limited.
     */
    public boolean tryAcquire(Long userId) {
        return acquire(userId).allowed();
    }

    /**
     * Atomically checks and records a chat attempt for userId, returning both the decision
     * and the current number of attempts inside the rolling window.
     */
    public AcquireResult acquire(Long userId) {
        if (userId == null) {
            return new AcquireResult(false, 0, maxMessages);
        }
        Deque<Instant> timestamps = buckets.computeIfAbsent(userId, id -> new ArrayDeque<>());

        synchronized (timestamps) {
            Instant now = clock.instant();
            Instant cutoff = now.minus(window);
            while (!timestamps.isEmpty() && !timestamps.peekFirst().isAfter(cutoff)) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= maxMessages) {
                return new AcquireResult(false, timestamps.size(), maxMessages);
            }
            timestamps.addLast(now);
            return new AcquireResult(true, timestamps.size(), maxMessages);
        }
    }

    /**
     * Resets rate-limit state (useful in integration test setup).
     */
    public void reset() {
        buckets.clear();
    }
}
