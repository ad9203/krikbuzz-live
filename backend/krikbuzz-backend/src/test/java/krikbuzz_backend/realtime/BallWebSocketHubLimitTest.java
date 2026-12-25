package krikbuzz_backend.realtime;

import krikbuzz_backend.repository.MatchRepository;
import krikbuzz_backend.service.BallService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BallWebSocketHubLimitTest {

    @Test
    void enforcesMaxConnectionsAtomicallyHandlesDuplicateCleanupAndAllowsReconnect() throws Exception {
        BallWebSocketHub hub = new BallWebSocketHub(new ObjectMapper(), 5, 32, 32, 1);
        try {
            int threads = 20;
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            CountDownLatch start = new CountDownLatch(1);
            AtomicInteger accepted = new AtomicInteger(0);
            AtomicInteger rejected = new AtomicInteger(0);
            List<BallClientConnection> connections = new CopyOnWriteArrayList<>();

            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                final String sid = "s-" + i;
                futures.add(pool.submit(() -> {
                    try {
                        start.await();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                    BallClientConnection conn = hub.registerBuffering(sid, "demo", 0L, p -> {}, s -> {});
                    if (conn != null) {
                        accepted.incrementAndGet();
                        connections.add(conn);
                    } else {
                        rejected.incrementAndGet();
                    }
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(5, TimeUnit.SECONDS);
            }
            pool.shutdownNow();

            assertEquals(5, accepted.get());
            assertEquals(15, rejected.get());
            assertEquals(5, hub.totalActiveConnections());
            assertEquals(5, hub.activeConnectionCount("demo"));

            // Double unregister/close on the same session must decrement exactly once
            BallClientConnection first = connections.get(0);
            first.close();
            hub.unregister("demo", first.getId());
            assertEquals(4, hub.totalActiveConnections());

            // Freed slot allows a new connection to reconnect cleanly
            BallClientConnection replacement = hub.registerBuffering("reconnect-1", "demo", 0L, p -> {}, s -> {});
            assertNotNull(replacement);
            assertEquals(5, hub.totalActiveConnections());

            hub.shutdown();
            assertEquals(0, hub.totalActiveConnections());
            assertEquals(0, hub.activeConnectionCount("demo"));
        } finally {
            hub.shutdown();
        }
    }

    @Test
    void handlerRejectsConnectionAboveCapWithCloseCode1013WithoutLeakingSlot() throws Exception {
        BallWebSocketHub hub = new BallWebSocketHub(new ObjectMapper(), 1, 32, 32, 1);
        BallService ballService = mock(BallService.class);
        MatchRepository matchRepository = mock(MatchRepository.class);
        when(matchRepository.existsById("demo")).thenReturn(true);
        when(ballService.getReplaySnapshot("demo", 0L))
                .thenReturn(new BallService.ReplaySnapshot(0L, List.of()));

        LiveBallWebSocketHandler handler = new LiveBallWebSocketHandler(hub, ballService, matchRepository);
        try {
            WebSocketSession s1 = mockOpenSession("ws-1", "ws://localhost:8080/ws?matchId=demo&since=0");
            WebSocketSession s2 = mockOpenSession("ws-2", "ws://localhost:8080/ws?matchId=demo&since=0");

            handler.afterConnectionEstablished(s1);
            assertEquals(1, hub.totalActiveConnections());
            assertEquals(1, hub.activeConnectionCount("demo"));

            handler.afterConnectionEstablished(s2);
            ArgumentCaptor<CloseStatus> statusCaptor = ArgumentCaptor.forClass(CloseStatus.class);
            verify(s2).close(statusCaptor.capture());
            assertEquals(1013, statusCaptor.getValue().getCode());
            assertEquals(1, hub.totalActiveConnections());
            assertEquals(1, hub.activeConnectionCount("demo"));

            Map<?, ?> activeSessions = (Map<?, ?>) ReflectionTestUtils.getField(handler, "activeSessions");
            assertNotNull(activeSessions);
            assertEquals(1, activeSessions.size());
            assertTrue(activeSessions.containsKey("ws-1"));
            assertFalse(activeSessions.containsKey("ws-2"));

            handler.afterConnectionClosed(s1, CloseStatus.NORMAL);
            assertEquals(0, hub.totalActiveConnections());
            assertEquals(0, hub.activeConnectionCount("demo"));
            assertEquals(0, activeSessions.size());
        } finally {
            hub.shutdown();
        }
    }

    @Test
    void handlerCleansUpSessionAndHubSlotWhenReplaySnapshotThrows() throws Exception {
        BallWebSocketHub hub = new BallWebSocketHub(new ObjectMapper(), 1, 32, 32, 1);
        BallService ballService = mock(BallService.class);
        MatchRepository matchRepository = mock(MatchRepository.class);
        when(matchRepository.existsById("demo")).thenReturn(true);
        when(ballService.getReplaySnapshot("demo", 0L))
                .thenThrow(new RuntimeException("Simulated DB outage"))
                .thenReturn(new BallService.ReplaySnapshot(0L, List.of()));

        LiveBallWebSocketHandler handler = new LiveBallWebSocketHandler(hub, ballService, matchRepository);
        try {
            WebSocketSession failing = mockOpenSession("ws-fail", "ws://localhost:8080/ws?matchId=demo&since=0");
            handler.afterConnectionEstablished(failing);

            ArgumentCaptor<CloseStatus> statusCaptor = ArgumentCaptor.forClass(CloseStatus.class);
            verify(failing).close(statusCaptor.capture());
            assertEquals(CloseStatus.SERVER_ERROR.getCode(), statusCaptor.getValue().getCode());

            Map<?, ?> activeSessions = (Map<?, ?>) ReflectionTestUtils.getField(handler, "activeSessions");
            assertNotNull(activeSessions);
            assertEquals(0, activeSessions.size());
            assertEquals(0, hub.totalActiveConnections());
            assertEquals(0, hub.activeConnectionCount("demo"));

            // Slot was fully released: subsequent connection succeeds cleanly
            WebSocketSession recovered = mockOpenSession("ws-ok", "ws://localhost:8080/ws?matchId=demo&since=0");
            handler.afterConnectionEstablished(recovered);
            assertEquals(1, activeSessions.size());
            assertEquals(1, hub.totalActiveConnections());
            assertEquals(1, hub.activeConnectionCount("demo"));
        } finally {
            hub.shutdown();
        }
    }

    private static WebSocketSession mockOpenSession(String id, String uri) {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn(id);
        when(session.getUri()).thenReturn(URI.create(uri));
        when(session.isOpen()).thenReturn(true);
        return session;
    }
}
