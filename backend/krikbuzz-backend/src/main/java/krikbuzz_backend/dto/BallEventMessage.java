package krikbuzz_backend.dto;

import krikbuzz_backend.entity.Ball;
import krikbuzz_backend.entity.Match;
import krikbuzz_backend.service.BallScoringRules;

import java.time.LocalDateTime;

/**
 * WebSocket event payload broadcast for each committed ball delivery.
 */
public record BallEventMessage(
        String type,
        Long seq,
        String matchId,
        Integer cycle,
        Integer innings,
        Integer overNumber,
        Integer batterRuns,
        Integer extraRuns,
        Integer totalRuns,
        boolean wicket,
        boolean legalDelivery,
        String extraType,
        String commentary,
        LocalDateTime createdAt,
        ScoreboardSnapshot scoreboard
) {
    public record ScoreboardSnapshot(
            Integer currentCycle,
            Integer currentInnings,
            Integer totalRuns,
            Integer wickets,
            Integer legalBalls,
            String overs,
            double runRate
    ) {
        public static ScoreboardSnapshot fromMatch(Match match) {
            int totalRuns = match.getTotalRuns() != null ? match.getTotalRuns() : 0;
            int wickets = match.getWickets() != null ? match.getWickets() : 0;
            int legalBalls = match.getLegalBalls() != null ? match.getLegalBalls() : 0;
            return new ScoreboardSnapshot(
                    match.getCurrentCycle(),
                    match.getCurrentInnings() != null ? match.getCurrentInnings() : 1,
                    totalRuns,
                    wickets,
                    legalBalls,
                    BallScoringRules.formatOvers(legalBalls),
                    BallScoringRules.calculateRunRate(totalRuns, legalBalls)
            );
        }
    }

    public static BallEventMessage fromBallAndMatch(Ball ball, Match match) {
        return new BallEventMessage(
                "ball",
                ball.getSeq(),
                ball.getMatchId(),
                ball.getCycle(),
                ball.getInnings(),
                ball.getOverNumber(),
                ball.getBatterRuns(),
                ball.getExtraRuns(),
                ball.getTotalRuns(),
                ball.isWicket(),
                ball.isLegalDelivery(),
                ball.getExtraType(),
                ball.getCommentary(),
                ball.getCreatedAt(),
                match != null ? ScoreboardSnapshot.fromMatch(match) : null
        );
    }

    public static BallEventMessage fromReplayBall(Ball ball) {
        return fromBallAndMatch(ball, null);
    }

    public static BallEventMessage fromReplayBallWithCommentary(Ball ball, String commentaryOverride) {
        String commentary = (commentaryOverride != null && !commentaryOverride.isBlank())
                ? commentaryOverride
                : ball.getCommentary();
        return new BallEventMessage(
                "ball",
                ball.getSeq(),
                ball.getMatchId(),
                ball.getCycle(),
                ball.getInnings(),
                ball.getOverNumber(),
                ball.getBatterRuns(),
                ball.getExtraRuns(),
                ball.getTotalRuns(),
                ball.isWicket(),
                ball.isLegalDelivery(),
                ball.getExtraType(),
                commentary,
                ball.getCreatedAt(),
                null
        );
    }
}
