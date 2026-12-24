package krikbuzz_backend.dto;

public record LeaderboardEntryResponse(
        int rank,
        Long userId,
        String displayName,
        int totalPoints,
        int predictionsCount,
        int exactCount
) {}
