package krikbuzz_backend.realtime;

import jakarta.annotation.PreDestroy;
import krikbuzz_backend.dto.BallEventMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import tools.jackson.databind.ObjectMapper;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * In-memory single-instance WebSocket fan-out hub.
 * Receives BallCommittedEvent strictly AFTER_COMMIT so rolled-back balls are never broadcast.
 */
@Component
public class BallWebSocketHub {

    private static final Logger log = LoggerFactory.getLogger(BallWebSocketHub.class);

    private final ObjectMapper objectMapper;
    private final int maxConnections;
    private final int outboundQueueCapacity;
    private final int maxBufferSize;
    private final ExecutorService writerExecutor;
    private final AtomicInteger totalConnections = new AtomicInteger(0);
    private final ConcurrentHashMap<String, Set<BallClientConnection>> connectionsByMatch = new ConcurrentHashMap<>();

    public BallWebSocketHub(
            ObjectMapper objectMapper,
            @Value("${app.ws.max-connections:200}") int maxConnections,
            @Value("${app.ws.outbound-queue-capacity:256}") int outboundQueueCapacity,
            @Value("${app.ws.max-buffer-size:512}") int maxBufferSize,
            @Value("${app.ws.writer-threads:4}") int writerThreads) {
        this.objectMapper = objectMapper;
        this.maxConnections = Math.max(1, maxConnections);
        this.outboundQueueCapacity = Math.max(16, outboundQueueCapacity);
        this.maxBufferSize = Math.max(16, maxBufferSize);
        int threads = Math.max(1, writerThreads);
        AtomicInteger idx = new AtomicInteger(1);
        this.writerExecutor = Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r, "ws-writer-" + idx.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
    }

    public int getMaxConnections() {
        return maxConnections;
    }

    public int totalActiveConnections() {
        return totalConnections.get();
    }

    /**
     * Atomically reserves a connection slot and registers the client in BUFFERING mode.
     * Returns null when the configured max-connections cap is reached.
     */
    public BallClientConnection registerBuffering(
            String sessionId,
            String matchId,
            long since,
            BallClientConnection.TextSender sender,
            BallClientConnection.SessionCloser closer) {
        if (!tryAcquireSlot()) {
            return null;
        }
        BallClientConnection connection = new BallClientConnection(
                sessionId,
                matchId,
                since,
                outboundQueueCapacity,
                maxBufferSize,
                this::serialize,
                sender,
                closer,
                writerExecutor,
                () -> unregister(matchId, sessionId)
        );
        try {
            connectionsByMatch.compute(matchId, (k, set) -> {
                Set<BallClientConnection> target = set != null ? set : ConcurrentHashMap.newKeySet();
                target.add(connection);
                return target;
            });
            return connection;
        } catch (RuntimeException ex) {
            totalConnections.decrementAndGet();
            throw ex;
        }
    }

    public void unregister(String matchId, String sessionId) {
        connectionsByMatch.computeIfPresent(matchId, (k, set) -> {
            if (set.removeIf(c -> c.getId().equals(sessionId))) {
                totalConnections.decrementAndGet();
            }
            return set.isEmpty() ? null : set;
        });
    }

    private boolean tryAcquireSlot() {
        while (true) {
            int current = totalConnections.get();
            if (current >= maxConnections) {
                return false;
            }
            if (totalConnections.compareAndSet(current, current + 1)) {
                return true;
            }
        }
    }

    public int activeConnectionCount(String matchId) {
        Set<BallClientConnection> set = connectionsByMatch.get(matchId);
        return set != null ? set.size() : 0;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onBallCommitted(BallCommittedEvent committedEvent) {
        if (committedEvent == null || committedEvent.event() == null) {
            return;
        }
        String matchId = committedEvent.event().matchId();
        // Enforce strict per-connection enqueue order on the single writer:
        // 1. cycle_started (when rollover TX starts a new cycle)
        // 2. type:"ball" (existing contract untouched)
        // 3. match_result (strictly after the deciding ball)
        if (committedEvent.cycleStarted() != null) {
            broadcastControl(matchId, committedEvent.cycleStarted());
        }
        broadcast(committedEvent.event());
        if (committedEvent.matchResult() != null) {
            broadcastControl(matchId, committedEvent.matchResult());
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onPredictionSettled(PredictionSettledEvent settledEvent) {
        if (settledEvent == null || settledEvent.message() == null) {
            return;
        }
        broadcastControl(settledEvent.message().matchId(), settledEvent.message());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onChatMessageCommitted(ChatMessageCommittedEvent committedEvent) {
        if (committedEvent == null || committedEvent.message() == null) {
            return;
        }
        broadcastControl(committedEvent.message().matchId(), committedEvent.message());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onCommentaryCommitted(CommentaryCommittedEvent committedEvent) {
        if (committedEvent == null || committedEvent.message() == null) {
            return;
        }
        broadcastControl(committedEvent.message().matchId(), committedEvent.message());
    }

    private void broadcastControl(String matchId, Object message) {
        if (matchId == null || message == null) {
            return;
        }
        Set<BallClientConnection> set = connectionsByMatch.get(matchId);
        if (set == null || set.isEmpty()) {
            return;
        }
        String json = serializeObject(message);
        for (BallClientConnection connection : set) {
            connection.sendControlMessage(json);
        }
    }

    public void broadcast(BallEventMessage event) {
        if (event == null || event.matchId() == null) {
            return;
        }
        Set<BallClientConnection> set = connectionsByMatch.get(event.matchId());
        if (set == null || set.isEmpty()) {
            return;
        }
        for (BallClientConnection connection : set) {
            connection.onLiveEvent(event);
        }
    }

    private String serialize(BallEventMessage event) {
        return serializeObject(event);
    }

    private String serializeObject(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize WebSocket event", ex);
        }
    }

    @PreDestroy
    public void shutdown() {
        for (Set<BallClientConnection> set : connectionsByMatch.values()) {
            for (BallClientConnection connection : set) {
                connection.close();
            }
        }
        connectionsByMatch.clear();
        totalConnections.set(0);
        writerExecutor.shutdown();
        try {
            if (!writerExecutor.awaitTermination(3, TimeUnit.SECONDS)) {
                writerExecutor.shutdownNow();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            writerExecutor.shutdownNow();
        }
        log.info("WebSocket hub shut down cleanly.");
    }
}
