package krikbuzz_backend.realtime;

import krikbuzz_backend.dto.BallEventMessage;

/**
 * Domain event published inside BallService's write transaction and
 * forwarded to the WebSocket hub strictly AFTER_COMMIT.
 */
public record BallCommittedEvent(BallEventMessage event) {}
