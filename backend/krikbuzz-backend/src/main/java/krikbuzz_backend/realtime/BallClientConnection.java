package krikbuzz_backend.realtime;

import krikbuzz_backend.dto.BallEventMessage;
import org.springframework.web.socket.CloseStatus;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Executor;
import java.util.function.Function;

/**
 * Per-connection state machine implementing reconnect-safe replay:
 * BUFFERING -> REPLAYING (since < seq <= S) -> atomic drain (seq > S) -> LIVE.
 *
 * Guarantees per connection:
 * - Strictly increasing seq with zero gaps and zero duplicates across replay/live handoff.
 * - Single ordered writer draining a bounded queue (no concurrent session writes).
 * - Backpressure: slow consumers exceeding queue/buffer bounds are closed cleanly.
 */
public class BallClientConnection {

    public enum Mode {
        BUFFERING,
        REPLAYING,
        LIVE,
        CLOSED
    }

    @FunctionalInterface
    public interface TextSender {
        void sendText(String payload) throws IOException;
    }

    @FunctionalInterface
    public interface SessionCloser {
        void close(CloseStatus status);
    }

    private final String id;
    private final String matchId;
    private final long since;
    private final int maxQueueSize;
    private final int maxBufferSize;
    private final Function<BallEventMessage, String> serializer;
    private final TextSender sender;
    private final SessionCloser closer;
    private final Executor writerExecutor;
    private final Runnable onClosed;

    private final Object lock = new Object();
    private final TreeMap<Long, BallEventMessage> buffer = new TreeMap<>();
    private final ArrayDeque<String> outboundQueue = new ArrayDeque<>();

    private Mode mode = Mode.BUFFERING;
    private long lastEnqueuedSeq;
    private boolean draining = false;

    public BallClientConnection(
            String id,
            String matchId,
            long since,
            int maxQueueSize,
            int maxBufferSize,
            Function<BallEventMessage, String> serializer,
            TextSender sender,
            SessionCloser closer,
            Executor writerExecutor,
            Runnable onClosed) {
        this.id = id;
        this.matchId = matchId;
        this.since = since;
        this.lastEnqueuedSeq = since;
        this.maxQueueSize = Math.max(1, maxQueueSize);
        this.maxBufferSize = Math.max(1, maxBufferSize);
        this.serializer = serializer;
        this.sender = sender;
        this.closer = closer;
        this.writerExecutor = writerExecutor;
        this.onClosed = onClosed != null ? onClosed : () -> {};
    }

    public String getId() {
        return id;
    }

    public String getMatchId() {
        return matchId;
    }

    public long getSince() {
        return since;
    }

    public Mode getMode() {
        synchronized (lock) {
            return mode;
        }
    }

    /**
     * Called when a committed ball event is broadcast to this match.
     */
    public void onLiveEvent(BallEventMessage event) {
        if (event == null || event.seq() == null) {
            return;
        }
        boolean overflow = false;
        boolean scheduleDrain = false;

        synchronized (lock) {
            switch (mode) {
                case CLOSED -> {
                    return;
                }
                case BUFFERING, REPLAYING -> {
                    if (event.seq() <= lastEnqueuedSeq) {
                        return;
                    }
                    if (!buffer.containsKey(event.seq()) && buffer.size() >= maxBufferSize) {
                        overflow = true;
                        markClosedLocked();
                    } else {
                        buffer.putIfAbsent(event.seq(), event);
                    }
                }
                case LIVE -> {
                    if (event.seq() <= lastEnqueuedSeq) {
                        return;
                    }
                    if (!enqueueLocked(event)) {
                        overflow = true;
                        markClosedLocked();
                    } else {
                        scheduleDrain = startDrainIfIdleLocked();
                    }
                }
            }
        }

        if (overflow) {
            handleSlowConsumer();
            return;
        }
        if (scheduleDrain) {
            submitDrain();
        }
    }

    /**
     * Completes replay (since < seq <= snapshotSeq), drains buffered events with seq > snapshotSeq
     * sorted and deduplicated, and atomically switches this connection into LIVE mode.
     */
    public void completeReplayAndGoLive(long snapshotSeq, List<BallEventMessage> replayEvents) {
        boolean overflow = false;
        boolean scheduleDrain = false;

        synchronized (lock) {
            if (mode == Mode.CLOSED || mode == Mode.LIVE) {
                return;
            }
            mode = Mode.REPLAYING;

            // 1. Enqueue snapshot replay events in ascending order
            for (BallEventMessage event : replayEvents) {
                if (event == null || event.seq() == null) {
                    continue;
                }
                if (event.seq() <= lastEnqueuedSeq || event.seq() > snapshotSeq) {
                    continue;
                }
                if (!enqueueLocked(event)) {
                    overflow = true;
                    markClosedLocked();
                    break;
                }
            }

            // 2. Atomically discard already-replayed entries, drain buffered > S, and flip to LIVE
            if (!overflow) {
                long cutoff = Math.max(snapshotSeq, lastEnqueuedSeq);
                buffer.headMap(cutoff, true).clear();

                for (Map.Entry<Long, BallEventMessage> entry : buffer.entrySet()) {
                    if (!enqueueLocked(entry.getValue())) {
                        overflow = true;
                        markClosedLocked();
                        break;
                    }
                }
                buffer.clear();
            }

            if (!overflow) {
                mode = Mode.LIVE;
                scheduleDrain = startDrainIfIdleLocked();
            }
        }

        if (overflow) {
            handleSlowConsumer();
            return;
        }
        if (scheduleDrain) {
            submitDrain();
        }
    }

    /**
     * Enqueues a non-ball JSON notification (e.g. prediction_update) on LIVE connections
     * through the same single ordered writer without affecting seq/replay tracking.
     */
    public void sendControlMessage(String jsonPayload) {
        if (jsonPayload == null || jsonPayload.isBlank()) {
            return;
        }
        boolean overflow = false;
        boolean scheduleDrain = false;

        synchronized (lock) {
            if (mode != Mode.LIVE) {
                return;
            }
            if (outboundQueue.size() >= maxQueueSize) {
                overflow = true;
                markClosedLocked();
            } else {
                outboundQueue.addLast(jsonPayload);
                scheduleDrain = startDrainIfIdleLocked();
            }
        }

        if (overflow) {
            handleSlowConsumer();
            return;
        }
        if (scheduleDrain) {
            submitDrain();
        }
    }

    public void close() {
        boolean transitioned;
        synchronized (lock) {
            transitioned = mode != Mode.CLOSED;
            markClosedLocked();
        }
        if (transitioned) {
            onClosed.run();
        }
    }

    private boolean enqueueLocked(BallEventMessage event) {
        if (outboundQueue.size() >= maxQueueSize) {
            return false;
        }
        String payload = serializer.apply(event);
        outboundQueue.addLast(payload);
        lastEnqueuedSeq = event.seq();
        return true;
    }

    private boolean startDrainIfIdleLocked() {
        if (!draining && !outboundQueue.isEmpty() && mode != Mode.CLOSED) {
            draining = true;
            return true;
        }
        return false;
    }

    private void markClosedLocked() {
        mode = Mode.CLOSED;
        buffer.clear();
        outboundQueue.clear();
    }

    private void submitDrain() {
        try {
            writerExecutor.execute(this::drainLoop);
        } catch (RuntimeException ex) {
            close();
            closer.close(CloseStatus.SERVER_ERROR);
        }
    }

    private void drainLoop() {
        while (true) {
            String nextPayload;
            synchronized (lock) {
                if (mode == Mode.CLOSED || outboundQueue.isEmpty()) {
                    draining = false;
                    return;
                }
                nextPayload = outboundQueue.pollFirst();
            }

            try {
                sender.sendText(nextPayload);
            } catch (Exception ex) {
                close();
                closer.close(CloseStatus.SESSION_NOT_RELIABLE);
                return;
            }
        }
    }

    private void handleSlowConsumer() {
        onClosed.run();
        closer.close(new CloseStatus(CloseStatus.POLICY_VIOLATION.getCode(), "Slow consumer"));
    }
}
