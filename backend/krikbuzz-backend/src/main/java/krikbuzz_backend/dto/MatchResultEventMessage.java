package krikbuzz_backend.dto;

import krikbuzz_backend.entity.MatchCycleResult;
import krikbuzz_backend.service.BallScoringRules;

import java.time.LocalDateTime;

public record MatchResultEventMessage(
        String type,
        String matchId,
        Integer cycle,
        String teamA,
        String teamB,
        Integer target,
        Integer innings1Runs,
        Integer innings1Wickets,
        String innings1Overs,
        Integer innings2Runs,
        Integer innings2Wickets,
        String innings2Overs,
        String outcome,
        String winnerTeam,
        String marginType,
        Integer marginValue,
        String resultSummary,
        String endReason,
        Long finalSeq,
        LocalDateTime completedAt
) {
    public static MatchResultEventMessage fromEntity(MatchCycleResult entity) {
        return new MatchResultEventMessage(
                "match_result",
                entity.getMatchId(),
                entity.getCycle(),
                entity.getTeamA(),
                entity.getTeamB(),
                entity.getTarget(),
                entity.getInnings1Runs(),
                entity.getInnings1Wickets(),
                BallScoringRules.formatOvers(entity.getInnings1LegalBalls()),
                entity.getInnings2Runs(),
                entity.getInnings2Wickets(),
                BallScoringRules.formatOvers(entity.getInnings2LegalBalls()),
                entity.getOutcome().name(),
                entity.getWinnerTeam(),
                entity.getMarginType().name(),
                entity.getMarginValue(),
                entity.getResultSummary(),
                entity.getEndReason().name(),
                entity.getFinalSeq(),
                entity.getCompletedAt()
        );
    }
}
