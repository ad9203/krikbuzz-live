package krikbuzz_backend.commentary;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Immutable factual snapshot passed to AI commentary providers.
 * Contains strictly persisted Match and Ball data — never invented player names, venues, or shot details.
 */
public record CommentaryContext(
        String matchId,
        long seq,
        int cycle,
        int innings,
        String battingTeam,
        String bowlingTeam,
        int overNumber,
        int legalBallsInInnings,
        int batterRuns,
        int extraRuns,
        int totalRuns,
        String extraType,
        boolean wicket,
        boolean legalDelivery,
        int matchRuns,
        int matchWickets,
        String overs,
        double runRate
) {
    public Map<String, Object> toFactMap() {
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("matchId", matchId);
        facts.put("seq", seq);
        facts.put("cycle", cycle);
        facts.put("innings", innings);
        facts.put("battingTeam", battingTeam != null ? battingTeam : "");
        facts.put("bowlingTeam", bowlingTeam != null ? bowlingTeam : "");
        facts.put("overNumber", overNumber);
        facts.put("overs", overs != null ? overs : "0.0");
        facts.put("legalBallsInInnings", legalBallsInInnings);
        facts.put("batterRuns", batterRuns);
        facts.put("extraRuns", extraRuns);
        facts.put("totalRuns", totalRuns);
        facts.put("extraType", extraType != null ? extraType : "NONE");
        facts.put("wicket", wicket);
        facts.put("legalDelivery", legalDelivery);
        facts.put("scoreboard", matchRuns + "/" + matchWickets);
        facts.put("runRate", Math.round(runRate * 100.0) / 100.0);
        return facts;
    }
}
