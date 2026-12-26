package krikbuzz_backend.realtime;

import krikbuzz_backend.dto.BallEventMessage;
import krikbuzz_backend.dto.CycleStartedEventMessage;
import krikbuzz_backend.dto.MatchResultEventMessage;

/**
 * Coordinated AFTER_COMMIT domain event guaranteeing strict WebSocket enqueue order:
 * cycle_started (if new cycle) -> ball -> match_result (if deciding ball).
 */
public record BallCommittedEvent(
        BallEventMessage event,
        MatchResultEventMessage matchResult,
        CycleStartedEventMessage cycleStarted
) {
    public BallCommittedEvent(BallEventMessage event) {
        this(event, null, null);
    }
}
