package krikbuzz_backend.service;

import krikbuzz_backend.commentary.CommentaryContext;
import krikbuzz_backend.entity.Ball;
import krikbuzz_backend.entity.Match;
import krikbuzz_backend.repository.BallRepository;
import krikbuzz_backend.repository.MatchRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Opt-in startup recovery sweep for recent balls missing COMPLETED AI commentary.
 * Disabled by default (COMMENTARY_RECOVERY_ENABLED=false) to prevent unintended API spikes on restart.
 * Reconstructs exact per-ball running scoreboard facts and reuses idempotent DB claims.
 */
@Component
public class CommentaryRecoveryRunner {

    private static final Logger log = LoggerFactory.getLogger(CommentaryRecoveryRunner.class);

    private final MatchRepository matchRepository;
    private final BallRepository ballRepository;
    private final BallCommentaryPersistenceService persistenceService;
    private final BallCommentaryService commentaryService;
    private final boolean recoveryEnabled;
    private final String matchId;
    private final int batchSize;

    public CommentaryRecoveryRunner(
            MatchRepository matchRepository,
            BallRepository ballRepository,
            BallCommentaryPersistenceService persistenceService,
            BallCommentaryService commentaryService,
            @Value("${app.commentary.recovery-enabled:false}") boolean recoveryEnabled,
            @Value("${app.simulator.match-id:demo}") String matchId,
            @Value("${app.commentary.recovery-batch-size:10}") int batchSize) {
        this.matchRepository = matchRepository;
        this.ballRepository = ballRepository;
        this.persistenceService = persistenceService;
        this.commentaryService = commentaryService;
        this.recoveryEnabled = recoveryEnabled;
        this.matchId = matchId;
        this.batchSize = Math.max(1, Math.min(batchSize, 50));
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        if (!recoveryEnabled || !commentaryService.isEnabled()) {
            return;
        }
        int submitted = recoverRecentMissingCommentary(matchId, batchSize);
        log.info("Commentary recovery sweep finished (matchId={}, batchSize={}, submitted={}).",
                matchId, batchSize, submitted);
    }

    public int recoverRecentMissingCommentary(String targetMatchId, int limit) {
        Match match = matchRepository.findById(targetMatchId).orElse(null);
        if (match == null) {
            return 0;
        }
        List<Ball> recent = ballRepository.findByMatchIdOrderBySeqDesc(targetMatchId, PageRequest.of(0, Math.max(1, limit)));
        if (recent.isEmpty()) {
            return 0;
        }
        List<Long> seqs = recent.stream().map(Ball::getSeq).toList();
        Map<Long, String> completed = persistenceService.getCompletedCommentaryBySeq(targetMatchId, seqs);

        // Precompute exact running scoreboard totals per (cycle, innings, seq) so historical recovery
        // never attaches a later ball's scoreboard to an earlier delivery.
        Map<String, List<Ball>> inningsCache = new HashMap<>();
        int submitted = 0;
        for (Ball ball : recent) {
            if (completed.containsKey(ball.getSeq())) {
                continue;
            }
            int cycle = ball.getCycle();
            int innings = ball.getInnings() != null ? ball.getInnings() : 1;
            String battingTeam = innings == 2 ? match.getTeamB() : match.getTeamA();
            String bowlingTeam = innings == 2 ? match.getTeamA() : match.getTeamB();

            String cacheKey = cycle + ":" + innings;
            List<Ball> inningsBalls = inningsCache.computeIfAbsent(
                    cacheKey,
                    k -> ballRepository.findByMatchIdAndCycleAndInningsOrderBySeqAsc(targetMatchId, cycle, innings)
            );
            int matchRuns = 0;
            int matchWickets = 0;
            int legalBalls = 0;
            for (Ball b : inningsBalls) {
                if (b.getSeq() > ball.getSeq()) {
                    break;
                }
                matchRuns += b.getTotalRuns() != null ? b.getTotalRuns() : 0;
                if (b.isWicket()) matchWickets++;
                if (b.isLegalDelivery()) legalBalls++;
            }

            CommentaryContext context = new CommentaryContext(
                    ball.getMatchId(),
                    ball.getSeq(),
                    cycle,
                    innings,
                    battingTeam,
                    bowlingTeam,
                    ball.getOverNumber() != null ? ball.getOverNumber() : 0,
                    legalBalls,
                    ball.getBatterRuns() != null ? ball.getBatterRuns() : 0,
                    ball.getExtraRuns() != null ? ball.getExtraRuns() : 0,
                    ball.getTotalRuns() != null ? ball.getTotalRuns() : 0,
                    ball.getExtraType(),
                    ball.isWicket(),
                    ball.isLegalDelivery(),
                    matchRuns,
                    matchWickets,
                    BallScoringRules.formatOvers(legalBalls),
                    BallScoringRules.calculateRunRate(matchRuns, legalBalls)
            );
            if (commentaryService.submitAsync(context)) {
                submitted++;
            }
        }
        return submitted;
    }
}
