package krikbuzz_backend.ask;

import krikbuzz_backend.ask.MatchContextSnapshot.ChaseInfo;
import krikbuzz_backend.ask.MatchContextSnapshot.DeliveryFact;
import krikbuzz_backend.ask.MatchContextSnapshot.InningsSummary;
import krikbuzz_backend.ask.MatchContextSnapshot.OverSummary;
import krikbuzz_backend.entity.Ball;
import krikbuzz_backend.entity.Match;
import krikbuzz_backend.repository.BallRepository;
import krikbuzz_backend.repository.MatchRepository;
import krikbuzz_backend.service.BallCommentaryPersistenceService;
import krikbuzz_backend.service.BallScoringRules;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Retrieves current-cycle match and ball facts from PostgreSQL inside a short read-only transaction.
 * Computes every cricket statistic deterministically in Java (never LLM-generated SQL).
 * Context stays bounded (~4,000 chars) by limiting recent deliveries and commentary snippet length.
 */
@Service
public class MatchFactsService {

    public static final int MAX_RECENT_DELIVERIES = 12;
    public static final int MAX_COMMENTARY_SNIPPET_LENGTH = 160;

    private final MatchRepository matchRepository;
    private final BallRepository ballRepository;
    private final BallCommentaryPersistenceService commentaryPersistenceService;
    private final int oversPerInnings;

    public MatchFactsService(
            MatchRepository matchRepository,
            BallRepository ballRepository,
            BallCommentaryPersistenceService commentaryPersistenceService,
            @Value("${app.simulator.overs-per-innings:20}") int oversPerInnings) {
        this.matchRepository = matchRepository;
        this.ballRepository = ballRepository;
        this.commentaryPersistenceService = commentaryPersistenceService;
        this.oversPerInnings = Math.max(1, oversPerInnings);
    }

    @Transactional(readOnly = true)
    public MatchContextSnapshot buildSnapshot(String matchId) {
        Match match = matchRepository.findById(matchId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Match not found"));

        int cycle = match.getCurrentCycle();
        int currentInnings = match.getCurrentInnings() != null ? match.getCurrentInnings() : 1;
        String battingTeam = currentInnings == 2 ? match.getTeamB() : match.getTeamA();
        String bowlingTeam = currentInnings == 2 ? match.getTeamA() : match.getTeamB();

        // Strictly isolate reads to the active cycle so prior cycles never contaminate answers.
        List<Ball> innings1Balls = ballRepository.findByMatchIdAndCycleAndInningsOrderBySeqAsc(matchId, cycle, 1);
        List<Ball> innings2Balls = currentInnings == 2
                ? ballRepository.findByMatchIdAndCycleAndInningsOrderBySeqAsc(matchId, cycle, 2)
                : List.of();

        InningsSummary innings1Summary = summarizeInnings(1, match.getTeamA(), innings1Balls);
        InningsSummary innings2Summary = (currentInnings == 2 || !innings2Balls.isEmpty())
                ? summarizeInnings(2, match.getTeamB(), innings2Balls)
                : null;

        List<Ball> currentBalls = currentInnings == 2 ? innings2Balls : innings1Balls;
        InningsSummary currentSummary = currentInnings == 2 && innings2Summary != null
                ? innings2Summary
                : innings1Summary;

        // Derive chase equation ONLY in innings 2 when innings 1 data exists for this cycle.
        ChaseInfo chase = null;
        if (currentInnings == 2 && !innings1Balls.isEmpty()) {
            int target = innings1Summary.totalRuns() + 1;
            int runsRequired = Math.max(0, target - currentSummary.totalRuns());
            int maxLegalBalls = oversPerInnings * BallScoringRules.BALLS_PER_OVER;
            int ballsRemaining = Math.max(0, maxLegalBalls - currentSummary.legalBalls());
            Double requiredRunRate = (runsRequired > 0 && ballsRemaining > 0)
                    ? BallScoringRules.calculateRunRate(runsRequired, ballsRemaining)
                    : null;
            chase = new ChaseInfo(target, runsRequired, ballsRemaining, requiredRunRate);
        }

        List<OverSummary> overSummaries = buildOverSummaries(currentBalls);
        List<OverSummary> completedOvers = overSummaries.stream().filter(OverSummary::completed).toList();
        OverSummary lastCompletedOver = completedOvers.isEmpty()
                ? null
                : completedOvers.get(completedOvers.size() - 1);
        OverSummary currentOver = overSummaries.stream()
                .filter(o -> !o.completed())
                .reduce((first, second) -> second)
                .orElse(null);
        OverSummary highestCompletedOver = completedOvers.stream()
                .max(Comparator.comparingInt(OverSummary::runs)
                        .thenComparingInt(OverSummary::overNumber))
                .orElse(null);
        OverSummary lowestCompletedOver = completedOvers.stream()
                .min(Comparator.comparingInt(OverSummary::runs)
                        .thenComparingInt(OverSummary::overNumber))
                .orElse(null);

        List<DeliveryFact> recentDeliveries = buildRecentDeliveries(matchId, currentBalls);

        return new MatchContextSnapshot(
                match.getId(),
                match.getTeamA(),
                match.getTeamB(),
                match.getStatus(),
                cycle,
                currentInnings,
                battingTeam,
                bowlingTeam,
                oversPerInnings,
                currentSummary,
                innings1Summary,
                innings2Summary,
                chase,
                lastCompletedOver,
                currentOver,
                highestCompletedOver,
                lowestCompletedOver,
                recentDeliveries
        );
    }

    private InningsSummary summarizeInnings(int innings, String battingTeam, List<Ball> balls) {
        int totalRuns = 0;
        int wickets = 0;
        int legalBalls = 0;
        int illegalBalls = 0;
        int dotBalls = 0;
        int fours = 0;
        int sixes = 0;
        int totalExtras = 0;
        int wideRuns = 0;
        int wideCount = 0;
        int noBallRuns = 0;
        int noBallCount = 0;
        int byeRuns = 0;
        int byeCount = 0;
        int legByeRuns = 0;
        int legByeCount = 0;

        for (Ball b : balls) {
            int br = b.getBatterRuns() != null ? b.getBatterRuns() : 0;
            int er = b.getExtraRuns() != null ? b.getExtraRuns() : 0;
            int tr = b.getTotalRuns() != null ? b.getTotalRuns() : (br + er);

            totalRuns += tr;
            totalExtras += er;
            if (b.isWicket()) wickets++;
            if (b.isLegalDelivery()) {
                legalBalls++;
                if (tr == 0 && !b.isWicket()) {
                    dotBalls++;
                }
            } else {
                illegalBalls++;
            }
            if (br == 4) fours++;
            if (br == 6) sixes++;

            String extraType = b.getExtraType();
            if ("WIDE".equals(extraType)) {
                wideCount++;
                wideRuns += er;
            } else if ("NO_BALL".equals(extraType)) {
                noBallCount++;
                noBallRuns += er;
            } else if ("BYE".equals(extraType)) {
                byeCount++;
                byeRuns += er;
            } else if ("LEG_BYE".equals(extraType)) {
                legByeCount++;
                legByeRuns += er;
            }
        }

        return new InningsSummary(
                innings,
                battingTeam,
                totalRuns,
                wickets,
                legalBalls,
                illegalBalls,
                balls.size(),
                BallScoringRules.formatOvers(legalBalls),
                BallScoringRules.calculateRunRate(totalRuns, legalBalls),
                dotBalls,
                fours,
                sixes,
                totalExtras,
                wideRuns,
                wideCount,
                noBallRuns,
                noBallCount,
                byeRuns,
                byeCount,
                legByeRuns,
                legByeCount
        );
    }

    private List<OverSummary> buildOverSummaries(List<Ball> balls) {
        if (balls.isEmpty()) {
            return List.of();
        }
        Map<Integer, int[]> byOver = new LinkedHashMap<>();
        // int[] = { runs, wickets, extras, legalBalls, totalDeliveries }
        for (Ball b : balls) {
            int over = b.getOverNumber() != null ? b.getOverNumber() : 0;
            int[] stats = byOver.computeIfAbsent(over, k -> new int[5]);
            stats[0] += b.getTotalRuns() != null ? b.getTotalRuns() : 0;
            if (b.isWicket()) stats[1]++;
            stats[2] += b.getExtraRuns() != null ? b.getExtraRuns() : 0;
            if (b.isLegalDelivery()) stats[3]++;
            stats[4]++;
        }

        List<OverSummary> summaries = new ArrayList<>(byOver.size());
        for (Map.Entry<Integer, int[]> entry : byOver.entrySet()) {
            int[] s = entry.getValue();
            boolean completed = s[3] >= BallScoringRules.BALLS_PER_OVER;
            summaries.add(new OverSummary(entry.getKey(), s[0], s[1], s[2], s[3], s[4], completed));
        }
        return summaries;
    }

    private List<DeliveryFact> buildRecentDeliveries(String matchId, List<Ball> currentBalls) {
        if (currentBalls.isEmpty()) {
            return List.of();
        }
        // Compute over.ball positions chronologically across the current innings
        int[] legalCountPerBall = new int[currentBalls.size()];
        int prevOver = -1;
        int legalInOver = 0;
        for (int i = 0; i < currentBalls.size(); i++) {
            Ball b = currentBalls.get(i);
            int over = b.getOverNumber() != null ? b.getOverNumber() : 0;
            if (over != prevOver) {
                legalInOver = 0;
                prevOver = over;
            }
            if (b.isLegalDelivery()) {
                legalInOver++;
            }
            legalCountPerBall[i] = legalInOver;
        }

        int start = Math.max(0, currentBalls.size() - MAX_RECENT_DELIVERIES);
        List<Ball> window = currentBalls.subList(start, currentBalls.size());
        Map<Long, String> aiCommentary = commentaryPersistenceService.getCompletedCommentaryBySeq(
                matchId,
                window.stream().map(Ball::getSeq).toList()
        );

        List<DeliveryFact> facts = new ArrayList<>(window.size());
        for (int i = start; i < currentBalls.size(); i++) {
            Ball b = currentBalls.get(i);
            int over = b.getOverNumber() != null ? b.getOverNumber() : 0;
            String rawCommentary = aiCommentary.getOrDefault(b.getSeq(), b.getCommentary());
            String snippet = truncateSnippet(rawCommentary);

            facts.add(new DeliveryFact(
                    b.getSeq(),
                    b.getInnings() != null ? b.getInnings() : 1,
                    over + "." + legalCountPerBall[i],
                    b.getBatterRuns() != null ? b.getBatterRuns() : 0,
                    b.getExtraRuns() != null ? b.getExtraRuns() : 0,
                    b.getTotalRuns() != null ? b.getTotalRuns() : 0,
                    b.getExtraType(),
                    b.isWicket(),
                    b.isLegalDelivery(),
                    snippet
            ));
        }
        return facts;
    }

    private static String truncateSnippet(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String cleaned = raw.replaceAll("[\\r\\n\\t]+", " ").replaceAll("\\s+", " ").trim();
        if (cleaned.length() <= MAX_COMMENTARY_SNIPPET_LENGTH) {
            return cleaned;
        }
        return cleaned.substring(0, MAX_COMMENTARY_SNIPPET_LENGTH - 3).trim() + "...";
    }
}
