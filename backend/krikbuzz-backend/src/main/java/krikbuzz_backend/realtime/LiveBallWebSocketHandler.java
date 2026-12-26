package krikbuzz_backend.realtime;

import krikbuzz_backend.repository.MatchRepository;
import krikbuzz_backend.service.BallService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.net.URI;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class LiveBallWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(LiveBallWebSocketHandler.class);

    private final BallWebSocketHub hub;
    private final BallService ballService;
    private final MatchRepository matchRepository;
    private final Map<String, BallClientConnection> activeSessions = new ConcurrentHashMap<>();

    public LiveBallWebSocketHandler(
            BallWebSocketHub hub,
            BallService ballService,
            MatchRepository matchRepository) {
        this.hub = hub;
        this.ballService = ballService;
        this.matchRepository = matchRepository;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        URI uri = session.getUri();
        if (uri == null) {
            safeClose(session, new CloseStatus(CloseStatus.BAD_DATA.getCode(), "Missing query parameters"));
            return;
        }

        var params = UriComponentsBuilder.fromUri(uri).build().getQueryParams();
        String matchId = params.getFirst("matchId");
        String sinceParam = params.getFirst("since");

        if (matchId == null || matchId.isBlank()) {
            safeClose(session, new CloseStatus(CloseStatus.POLICY_VIOLATION.getCode(), "matchId is required"));
            return;
        }
        matchId = matchId.trim();

        long since = 0L;
        if (sinceParam != null && !sinceParam.isBlank()) {
            try {
                since = Long.parseLong(sinceParam.trim());
            } catch (NumberFormatException ex) {
                safeClose(session, new CloseStatus(CloseStatus.POLICY_VIOLATION.getCode(), "since must be a non-negative integer"));
                return;
            }
            if (since < 0) {
                safeClose(session, new CloseStatus(CloseStatus.POLICY_VIOLATION.getCode(), "since cannot be negative"));
                return;
            }
        }

        if (!matchRepository.existsById(matchId)) {
            safeClose(session, new CloseStatus(CloseStatus.POLICY_VIOLATION.getCode(), "Match not found"));
            return;
        }

        // 1. Reserve slot atomically and register connection in BUFFERING mode BEFORE taking snapshot S
        BallClientConnection connection = hub.registerBuffering(
                session.getId(),
                matchId,
                since,
                payload -> sendSynchronized(session, payload),
                status -> safeClose(session, status)
        );
        if (connection == null) {
            log.warn("WebSocket connection rejected: max connections reached (cap={})", hub.getMaxConnections());
            // RFC 6455 close code 1013 = Try Again Later (server capacity reached)
            safeClose(session, new CloseStatus(1013, "Server busy: max connections reached"));
            return;
        }
        activeSessions.put(session.getId(), connection);

        try {
            // 2. Read latest committed sequence S and replay range since < seq <= S
            BallService.ReplaySnapshot snapshot = ballService.getReplaySnapshot(matchId, since);

            // 3-5. Replay, drain buffered events > S sorted/deduped, and atomically switch to LIVE
            connection.completeReplayAndGoLive(snapshot.snapshotSeq(), snapshot.events());
            log.debug("WebSocket session {} subscribed to match '{}' from since={} (snapshotSeq={}).",
                    session.getId(), matchId, since, snapshot.snapshotSeq());
        } catch (Exception ex) {
            log.warn("Failed to complete replay for session {} on match '{}': {}",
                    session.getId(), matchId, ex.getMessage());
            connection.close();
            activeSessions.remove(session.getId());
            safeClose(session, CloseStatus.SERVER_ERROR);
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        BallClientConnection connection = activeSessions.remove(session.getId());
        if (connection != null) {
            connection.close();
        }
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        BallClientConnection connection = activeSessions.remove(session.getId());
        if (connection != null) {
            connection.close();
        }
        safeClose(session, CloseStatus.SERVER_ERROR);
    }

    private void sendSynchronized(WebSocketSession session, String payload) throws IOException {
        synchronized (session) {
            if (!session.isOpen()) {
                throw new IOException("WebSocket session is closed");
            }
            session.sendMessage(new TextMessage(payload));
        }
    }

    private void safeClose(WebSocketSession session, CloseStatus status) {
        try {
            synchronized (session) {
                if (session.isOpen()) {
                    session.close(status);
                }
            }
        } catch (IOException ignored) {
            // Session already closed or broken
        }
    }
}
