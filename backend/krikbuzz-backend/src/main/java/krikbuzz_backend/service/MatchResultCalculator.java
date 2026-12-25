package krikbuzz_backend.service;

import krikbuzz_backend.entity.InningsEndReason;
import krikbuzz_backend.entity.MarginType;
import krikbuzz_backend.entity.Match;
import krikbuzz_backend.entity.MatchCycleResult;
import krikbuzz_backend.entity.MatchOutcome;

import java.time.LocalDateTime;

/**
 * Pure deterministic T20 innings-completion and match-result calculator.
 * No Super Over or DLS logic. Target reached always takes precedence over all-out/overs-exhausted.
 */
public final class MatchResultCalculator {

    private MatchResultCalculator() {
    }

    public record InningsCompletion(
            boolean targetReached,
            boolean allOut,
            boolean oversExhausted,
            boolean inningsEnded,
            InningsEndReason endReason
    ) {}

    public record ResultDecision(
            int target,
            MatchOutcome outcome,
            String winnerTeam,
            MarginType marginType,
            int marginValue,
            String resultSummary,
            InningsEndReason endReason
    ) {}

    public static InningsCompletion evaluateCompletion(
            int innings,
            int runs,
            int wickets,
            int legalBalls,
            int maxLegalBalls,
            Integer target) {
        boolean targetReached = innings == BallScoringRules.MAX_INNINGS
                && target != null
                && runs >= target;
        boolean allOut = wickets >= BallScoringRules.MAX_WICKETS_PER_INNINGS;
        boolean oversExhausted = legalBalls >= maxLegalBalls;
        boolean inningsEnded = targetReached || allOut || oversExhausted;

        InningsEndReason reason = null;
        if (targetReached) {
            reason = InningsEndReason.TARGET_REACHED;
        } else if (allOut) {
            reason = InningsEndReason.ALL_OUT;
        } else if (oversExhausted) {
            reason = InningsEndReason.OVERS_COMPLETED;
        }
        return new InningsCompletion(targetReached, allOut, oversExhausted, inningsEnded, reason);
    }

    public static ResultDecision calculate(
            String teamA,
            String teamB,
            int innings1Runs,
            int innings2Runs,
            int innings2Wickets,
            InningsEndReason endReason) {
        int target = innings1Runs + 1;
        if (innings2Runs >= target) {
            if (innings2Wickets >= BallScoringRules.MAX_WICKETS_PER_INNINGS) {
                throw new IllegalArgumentException(
                        "Cannot record a win by wickets when all 10 wickets have already fallen"
                );
            }
            int wicketsRemaining = BallScoringRules.MAX_WICKETS_PER_INNINGS - innings2Wickets;
            String summary = teamB + " won by " + wicketsRemaining + (wicketsRemaining == 1 ? " wicket" : " wickets");
            return new ResultDecision(
                    target,
                    MatchOutcome.WIN,
                    teamB,
                    MarginType.WICKETS,
                    wicketsRemaining,
                    summary,
                    InningsEndReason.TARGET_REACHED
            );
        }
        if (innings2Runs == innings1Runs) {
            return new ResultDecision(
                    target,
                    MatchOutcome.TIE,
                    null,
                    MarginType.NONE,
                    0,
                    "Match tied",
                    endReason != null ? endReason : InningsEndReason.OVERS_COMPLETED
            );
        }
        int runsMargin = innings1Runs - innings2Runs;
        String summary = teamA + " won by " + runsMargin + (runsMargin == 1 ? " run" : " runs");
        return new ResultDecision(
                target,
                MatchOutcome.WIN,
                teamA,
                MarginType.RUNS,
                runsMargin,
                summary,
                endReason != null ? endReason : InningsEndReason.OVERS_COMPLETED
        );
    }

    public static MatchCycleResult buildEntity(
            Match match,
            int cycle,
            int innings1Runs,
            int innings1Wickets,
            int innings1LegalBalls,
            int innings2Runs,
            int innings2Wickets,
            int innings2LegalBalls,
            InningsEndReason endReason,
            long finalSeq,
            LocalDateTime completedAt) {
        ResultDecision decision = calculate(
                match.getTeamA(),
                match.getTeamB(),
                innings1Runs,
                innings2Runs,
                innings2Wickets,
                endReason
        );

        MatchCycleResult entity = new MatchCycleResult();
        entity.setMatchId(match.getId());
        entity.setCycle(cycle);
        entity.setTeamA(match.getTeamA());
        entity.setTeamB(match.getTeamB());
        entity.setInnings1Runs(innings1Runs);
        entity.setInnings1Wickets(innings1Wickets);
        entity.setInnings1LegalBalls(innings1LegalBalls);
        entity.setInnings2Runs(innings2Runs);
        entity.setInnings2Wickets(innings2Wickets);
        entity.setInnings2LegalBalls(innings2LegalBalls);
        entity.setTarget(decision.target());
        entity.setOutcome(decision.outcome());
        entity.setWinnerTeam(decision.winnerTeam());
        entity.setMarginType(decision.marginType());
        entity.setMarginValue(decision.marginValue());
        entity.setResultSummary(decision.resultSummary());
        entity.setEndReason(decision.endReason());
        entity.setFinalSeq(finalSeq);
        entity.setCompletedAt(completedAt);
        return entity;
    }
}
