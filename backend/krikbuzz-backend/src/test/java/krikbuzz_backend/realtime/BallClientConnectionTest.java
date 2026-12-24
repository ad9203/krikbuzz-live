package krikbuzz_backend.realtime;

import krikbuzz_backend.dto.BallEventMessage;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class BallClientConnectionTest {

    private final Executor directExecutor = Runnable::run;

    @Test
    void replayAndLiveRaceProducesStrictlyOrderedDeduplicatedSequence() {
        List<Long> received = new ArrayList<>();
        AtomicBoolean closed = new AtomicBoolean(false);

        BallClientConnection conn = new BallClientConnection(
                "s1",
                "demo",
                0L,
                64,
                64,
                e -> String.valueOf(e.seq()),
                payload -> received.add(Long.parseLong(payload)),
                status -> closed.set(true),
                directExecutor,
                () -> {}
        );

        assertEquals(BallClientConnection.Mode.BUFFERING, conn.getMode());

        // Simulate concurrent live events arriving out of order & overlapping with snapshot S=4
        conn.onLiveEvent(ballEvent(6L));
        conn.onLiveEvent(ballEvent(4L)); // duplicate of snapshot edge
        conn.onLiveEvent(ballEvent(5L));
        conn.onLiveEvent(ballEvent(5L)); // duplicate inside buffer

        // Replay 1..4 completes and atomically switches to LIVE
        conn.completeReplayAndGoLive(4L, List.of(
                ballEvent(1L),
                ballEvent(2L),
                ballEvent(3L),
                ballEvent(4L)
        ));

        assertEquals(BallClientConnection.Mode.LIVE, conn.getMode());

        // Subsequent live events (plus a stale duplicate)
        conn.onLiveEvent(ballEvent(6L));
        conn.onLiveEvent(ballEvent(7L));
        conn.onLiveEvent(ballEvent(8L));

        assertEquals(List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L), received);
        assertFalse(closed.get());
    }

    @Test
    void slowConsumerOverflowClosesConnectionWithPolicyViolation() throws Exception {
        CountDownLatch sendEntered = new CountDownLatch(1);
        CountDownLatch allowSendExit = new CountDownLatch(1);
        AtomicReference<CloseStatus> closeStatus = new AtomicReference<>();
        var executor = Executors.newSingleThreadExecutor();

        try {
            BallClientConnection conn = new BallClientConnection(
                    "slow",
                    "demo",
                    0L,
                    2, // tiny queue to trigger backpressure deterministically
                    4,
                    e -> String.valueOf(e.seq()),
                    payload -> {
                        sendEntered.countDown();
                        try {
                            allowSendExit.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    },
                    closeStatus::set,
                    executor,
                    () -> {}
            );

            conn.completeReplayAndGoLive(0L, List.of());
            conn.onLiveEvent(ballEvent(1L));
            assertTrue(sendEntered.await(2, TimeUnit.SECONDS));

            // Fill queue (cap 2) and overflow on seq 4
            conn.onLiveEvent(ballEvent(2L));
            conn.onLiveEvent(ballEvent(3L));
            conn.onLiveEvent(ballEvent(4L));

            assertEquals(BallClientConnection.Mode.CLOSED, conn.getMode());
            assertNotNull(closeStatus.get());
            assertEquals(CloseStatus.POLICY_VIOLATION.getCode(), closeStatus.get().getCode());
        } finally {
            allowSendExit.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void closedConnectionIgnoresReplayAndLiveEvents() {
        List<String> sent = Collections.synchronizedList(new ArrayList<>());
        BallClientConnection conn = new BallClientConnection(
                "s-closed",
                "demo",
                0L,
                16,
                16,
                e -> String.valueOf(e.seq()),
                sent::add,
                status -> {},
                directExecutor,
                () -> {}
        );

        conn.close();
        conn.completeReplayAndGoLive(2L, List.of(ballEvent(1L), ballEvent(2L)));
        conn.onLiveEvent(ballEvent(3L));

        assertTrue(sent.isEmpty());
        assertEquals(BallClientConnection.Mode.CLOSED, conn.getMode());
    }

    private BallEventMessage ballEvent(long seq) {
        return new BallEventMessage(
                "ball", seq, "demo", 1, 1, 0,
                1, 0, 1, false, true, null, "test",
                LocalDateTime.now(), null
        );
    }
}
