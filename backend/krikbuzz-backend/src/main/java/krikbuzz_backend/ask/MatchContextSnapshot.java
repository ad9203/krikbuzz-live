package krikbuzz_backend.ask;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Immutable, bounded, strictly persisted match-fact snapshot passed to Ask the Match AI providers.
 * Contains zero player names, venues, leaderboard entries, or user PII.
 */
public record MatchContextSnapshot(
        String matchId,
        String teamA,
        String teamB,
        String status,
        int currentCycle,
        int currentInnings,
        String battingTeam,
        String bowlingTeam,
        int oversPerInnings,
        InningsSummary currentInningsSummary,
        InningsSummary innings1Summary,
        InningsSummary innings2Summary,
        ChaseInfo chase,
        OverSummary lastCompletedOver,
        OverSummary currentOver,
        OverSummary highestScoringCompletedOver,
        OverSummary lowestScoringCompletedOver,
        List<DeliveryFact> recentDeliveries
) {
    public record InningsSummary(
            int innings,
            String battingTeam,
            int totalRuns,
            int wickets,
            int legalBalls,
            int illegalBalls,
            int totalDeliveries,
            String overs,
            double runRate,
            int dotBalls,
            int fours,
            int sixes,
            int totalExtras,
            int wideRuns,
            int wideCount,
            int noBallRuns,
            int noBallCount,
            int byeRuns,
            int byeCount,
            int legByeRuns,
            int legByeCount
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("innings", innings);
            m.put("battingTeam", battingTeam);
            m.put("score", totalRuns + "/" + wickets);
            m.put("totalRuns", totalRuns);
            m.put("wickets", wickets);
            m.put("overs", overs);
            m.put("legalBalls", legalBalls);
            m.put("illegalBalls", illegalBalls);
            m.put("totalDeliveries", totalDeliveries);
            m.put("runRate", runRate);
            m.put("dotBalls", dotBalls);
            m.put("fours", fours);
            m.put("sixes", sixes);
            Map<String, Object> extras = new LinkedHashMap<>();
            extras.put("totalRuns", totalExtras);
            extras.put("wideRuns", wideRuns);
            extras.put("wideCount", wideCount);
            extras.put("noBallRuns", noBallRuns);
            extras.put("noBallCount", noBallCount);
            extras.put("byeRuns", byeRuns);
            extras.put("byeCount", byeCount);
            extras.put("legByeRuns", legByeRuns);
            extras.put("legByeCount", legByeCount);
            m.put("extras", extras);
            return m;
        }
    }

    public record ChaseInfo(
            int target,
            int runsRequired,
            int ballsRemaining,
            Double requiredRunRate
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("target", target);
            m.put("runsRequired", runsRequired);
            m.put("ballsRemaining", ballsRemaining);
            if (requiredRunRate != null) {
                m.put("requiredRunRate", requiredRunRate);
            }
            return m;
        }
    }

    public record OverSummary(
            int overNumber,
            int runs,
            int wickets,
            int extras,
            int legalBalls,
            int totalDeliveries,
            boolean completed
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("overNumber", overNumber);
            m.put("displayOver", overNumber + 1);
            m.put("runs", runs);
            m.put("wickets", wickets);
            m.put("extras", extras);
            m.put("legalBalls", legalBalls);
            m.put("totalDeliveries", totalDeliveries);
            m.put("completed", completed);
            return m;
        }
    }

    public record DeliveryFact(
            long seq,
            int innings,
            String displayOverBall,
            int batterRuns,
            int extraRuns,
            int totalRuns,
            String extraType,
            boolean wicket,
            boolean legalDelivery,
            String commentary
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("seq", seq);
            m.put("innings", innings);
            m.put("ball", displayOverBall);
            m.put("batterRuns", batterRuns);
            m.put("extraRuns", extraRuns);
            m.put("totalRuns", totalRuns);
            m.put("extraType", extraType != null ? extraType : "NONE");
            m.put("wicket", wicket);
            m.put("legalDelivery", legalDelivery);
            if (commentary != null && !commentary.isBlank()) {
                m.put("commentary", commentary);
            }
            return m;
        }
    }

    public Map<String, Object> toFactMap() {
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("matchId", matchId);
        facts.put("teamA", teamA);
        facts.put("teamB", teamB);
        facts.put("status", status);
        facts.put("currentCycle", currentCycle);
        facts.put("currentInnings", currentInnings);
        facts.put("battingTeam", battingTeam);
        facts.put("bowlingTeam", bowlingTeam);
        facts.put("oversPerInnings", oversPerInnings);
        facts.put("currentScore", currentInningsSummary.toMap());
        if (innings1Summary != null) {
            facts.put("innings1", innings1Summary.toMap());
        }
        if (innings2Summary != null) {
            facts.put("innings2", innings2Summary.toMap());
        }
        if (chase != null) {
            facts.put("chase", chase.toMap());
        }
        if (lastCompletedOver != null) {
            facts.put("lastCompletedOver", lastCompletedOver.toMap());
        }
        if (currentOver != null) {
            facts.put("currentOverInProgress", currentOver.toMap());
        }
        if (highestScoringCompletedOver != null) {
            facts.put("highestScoringCompletedOver", highestScoringCompletedOver.toMap());
        }
        if (lowestScoringCompletedOver != null) {
            facts.put("lowestScoringCompletedOver", lowestScoringCompletedOver.toMap());
        }
        facts.put("recentDeliveries", recentDeliveries.stream().map(DeliveryFact::toMap).toList());
        return facts;
    }
}
