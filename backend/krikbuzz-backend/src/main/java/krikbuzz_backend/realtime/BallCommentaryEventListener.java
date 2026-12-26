package krikbuzz_backend.realtime;

import krikbuzz_backend.commentary.CommentaryContext;
import krikbuzz_backend.dto.BallEventMessage;
import krikbuzz_backend.entity.Match;
import krikbuzz_backend.repository.MatchRepository;
import krikbuzz_backend.service.BallCommentaryService;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Listens for BallCommittedEvent AFTER_COMMIT and immediately hands off commentary generation
 * to the bounded async executor. Never delays ball persistence, simulator ticks, or WS ball fan-out.
 */
@Component
public class BallCommentaryEventListener {

    private final MatchRepository matchRepository;
    private final BallCommentaryService commentaryService;

    public BallCommentaryEventListener(
            MatchRepository matchRepository,
            BallCommentaryService commentaryService) {
        this.matchRepository = matchRepository;
        this.commentaryService = commentaryService;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onBallCommitted(BallCommittedEvent committedEvent) {
        if (committedEvent == null || committedEvent.event() == null || !commentaryService.isEnabled()) {
            return;
        }
        BallEventMessage event = committedEvent.event();
        if (event.matchId() == null || event.seq() == null) {
            return;
        }
        Match match = matchRepository.findById(event.matchId()).orElse(null);
        if (match == null) {
            return;
        }
        CommentaryContext context = buildContext(event, match);
        commentaryService.submitAsync(context);
    }

    static CommentaryContext buildContext(BallEventMessage event, Match match) {
        int innings = event.innings() != null ? event.innings() : 1;
        String battingTeam = innings == 2 ? match.getTeamB() : match.getTeamA();
        String bowlingTeam = innings == 2 ? match.getTeamA() : match.getTeamB();
        BallEventMessage.ScoreboardSnapshot sb = event.scoreboard();

        int matchRuns = sb != null && sb.totalRuns() != null ? sb.totalRuns() : 0;
        int matchWickets = sb != null && sb.wickets() != null ? sb.wickets() : 0;
        int legalBalls = sb != null && sb.legalBalls() != null ? sb.legalBalls() : 0;
        String overs = sb != null && sb.overs() != null ? sb.overs() : "0.0";
        double runRate = sb != null ? sb.runRate() : 0.0;

        return new CommentaryContext(
                event.matchId(),
                event.seq(),
                event.cycle() != null ? event.cycle() : 1,
                innings,
                battingTeam,
                bowlingTeam,
                event.overNumber() != null ? event.overNumber() : 0,
                legalBalls,
                event.batterRuns() != null ? event.batterRuns() : 0,
                event.extraRuns() != null ? event.extraRuns() : 0,
                event.totalRuns() != null ? event.totalRuns() : 0,
                event.extraType(),
                event.wicket(),
                event.legalDelivery(),
                matchRuns,
                matchWickets,
                overs,
                runRate
        );
    }
}
