package krikbuzz_backend.security;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Bounded, thread-safe rolling-window rate limiter for public /api/auth/signup and /api/auth/login.
 * Keys strictly by servlet remoteAddr (never trusts arbitrary client-supplied forwarded headers)
 * and never logs emails, passwords, JWTs, or credentials.
 */
@Component
public class AuthRateLimiter {

    private final int maxRequests;
    private final Duration window;
    private final int maxTrackedKeys;
    private final Clock clock;
    private final ConcurrentHashMap<String, Deque<Instant>> buckets = new ConcurrentHashMap<>();

    @Autowired
    public AuthRateLimiter(
            @Value("${app.auth.rate-limit.max-requests:20}") int maxRequests,
            @Value("${app.auth.rate-limit.window-seconds:60}") long windowSeconds,
            @Value("${app.auth.rate-limit.max-tracked-keys:10000}") int maxTrackedKeys) {
        this(
                maxRequests,
                Duration.ofSeconds(Math.max(1L, windowSeconds)),
                maxTrackedKeys,
                Clock.systemUTC()
        );
    }

    public AuthRateLimiter(int maxRequests, Duration window, int maxTrackedKeys, Clock clock) {
        this.maxRequests = Math.max(1, maxRequests);
        this.window = window;
        this.maxTrackedKeys = Math.max(1, maxTrackedKeys);
        this.clock = clock;
    }

    public boolean tryAcquire(String action, String remoteAddr) {
        String safeAction = (action == null || action.isBlank()) ? "auth" : action.trim();
        String safeIp = (remoteAddr == null || remoteAddr.isBlank()) ? "unknown" : remoteAddr.trim();
        String key = safeAction + ":" + safeIp;
        Instant now = clock.instant();
        Instant cutoff = now.minus(window);

        if (!buckets.containsKey(key) && buckets.size() >= maxTrackedKeys) {
            pruneExpired(cutoff);
            if (buckets.size() >= maxTrackedKeys) {
                evictOne();
            }
        }

        Deque<Instant> timestamps = buckets.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (timestamps) {
            while (!timestamps.isEmpty() && !timestamps.peekFirst().isAfter(cutoff)) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= maxRequests) {
                return false;
            }
            timestamps.addLast(now);
            return true;
        }
    }

    public int trackedKeyCount() {
        return buckets.size();
    }

    public void reset() {
        buckets.clear();
    }

    private void pruneExpired(Instant cutoff) {
        Iterator<Map.Entry<String, Deque<Instant>>> it = buckets.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Deque<Instant>> entry = it.next();
            Deque<Instant> queue = entry.getValue();
            synchronized (queue) {
                while (!queue.isEmpty() && !queue.peekFirst().isAfter(cutoff)) {
                    queue.pollFirst();
                }
                if (queue.isEmpty()) {
                    it.remove();
                }
            }
        }
    }

    private void evictOne() {
        Iterator<String> it = buckets.keySet().iterator();
        if (it.hasNext()) {
            buckets.remove(it.next());
        }
    }
}
