
package krikbuzz_backend.dto;

public record MatchResponse(
    String id,
    String teamA,
    String teamB,
    String status,
    Integer currentInnings,
    Integer totalRuns,
    Integer wickets,
    Integer legalBalls,
    String overs,
    double runRate,
    Integer currentCycle
) {}
