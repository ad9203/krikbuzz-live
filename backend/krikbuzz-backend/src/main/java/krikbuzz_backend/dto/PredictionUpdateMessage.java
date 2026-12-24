package krikbuzz_backend.dto;

import java.time.Instant;

/**
 * WebSocket event emitted AFTER_COMMIT when an over completes and predictions settle.
 * Separate from type="ball" so existing ball-stream consumers remain unaffected.
 */
public record PredictionUpdateMessage(
        String type,
        String matchId,
        Integer cycle,
        Integer innings,
        Integer overNumber,
        Integer actualRuns,
        String actualBucket,
        int settledCount,
        Instant timestamp
) {
    public static PredictionUpdateMessage of(
            String matchId,
            int cycle,
            int innings,
            int overNumber,
            int actualRuns,
            String actualBucket,
            int settledCount) {
        return new PredictionUpdateMessage(
                "prediction_update",
                matchId,
                cycle,
                innings,
                overNumber,
                actualRuns,
                actualBucket,
                settledCount,
                Instant.now()
        );
    }
}
