package krikbuzz_backend.dto;

import java.time.LocalDateTime;

public record PredictionResponse(
        Long id,
        String matchId,
        Integer cycle,
        Integer innings,
        Integer over,
        String bucket,
        String status,
        Integer actualRuns,
        String actualBucket,
        Integer points,
        LocalDateTime createdAt,
        LocalDateTime settledAt
) {}
