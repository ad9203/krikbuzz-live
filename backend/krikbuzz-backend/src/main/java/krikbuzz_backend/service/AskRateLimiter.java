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
 * Thread-safe rolling-window rate limiter for Ask the Match questions.
 * Default: maximum 5 questions per 60 seconds per authenticated FAN user.
 */
@Component
public class AskRateLimiter {

    public record AcquireResult(boolean allowed, int windowCount, int maxQuestions) {}

    private final int maxQuestions;
    private final Duration window;
    private final Clock clock;
    private final ConcurrentHashMap<Long, Deque<Instant>> buckets = new ConcurrentHashMap<>();

    @Autowired
    public AskRateLimiter(
            @Value("${app.ask.rate-limit.max-questions:5}") int maxQuestions,
            @Value("${app.ask.rate-limit.window-seconds:60}") long windowSeconds) {
        this(maxQuestions, Duration.ofSeconds(Math.max(1L, windowSeconds)), Clock.systemUTC());
    }

    public AskRateLimiter(int maxQuestions, Duration window, Clock clock) {
        this.maxQuestions = Math.max(1, maxQuestions);
        this.window = window;
        this.clock = clock;
    }

    public AcquireResult acquire(Long userId) {
        if (userId == null) {
            return new AcquireResult(false, 0, maxQuestions);
        }
        Deque<Instant> timestamps = buckets.computeIfAbsent(userId, id -> new ArrayDeque<>());
        synchronized (timestamps) {
            Instant now = clock.instant();
            Instant cutoff = now.minus(window);
            while (!timestamps.isEmpty() && !timestamps.peekFirst().isAfter(cutoff)) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= maxQuestions) {
                return new AcquireResult(false, timestamps.size(), maxQuestions);
            }
            timestamps.addLast(now);
            return new AcquireResult(true, timestamps.size(), maxQuestions);
        }
    }

    public void reset() {
        buckets.clear();
    }
}
