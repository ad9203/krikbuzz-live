package krikbuzz_backend.service;

import krikbuzz_backend.dto.BallHistoryResponse;
import krikbuzz_backend.dto.BallResponse;
import krikbuzz_backend.dto.CreateBallRequest;
import krikbuzz_backend.entity.Ball;
import krikbuzz_backend.entity.Match;
import krikbuzz_backend.repository.BallRepository;
import krikbuzz_backend.repository.MatchRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@Service
public class BallService {

    private final BallRepository ballRepository;
    private final MatchRepository matchRepository;

    public BallService(
            BallRepository ballRepository,
            MatchRepository matchRepository) {
        this.ballRepository = ballRepository;
        this.matchRepository = matchRepository;
    }

    @Transactional(readOnly = true)
    public BallHistoryResponse getBallsAfter(String matchId, Long since) {
        if (since == null || since < 0) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Sequence number cannot be negative"
            );
        }

        if (!matchRepository.existsById(matchId)) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Match not found"
            );
        }

        List<BallResponse> responses = ballRepository
                .findByMatchIdAndSeqGreaterThanOrderBySeqAsc(matchId, since)
                .stream()
                .map(BallService::toResponse)
                .toList();

        return new BallHistoryResponse(responses);
    }

    @Transactional
    public BallResponse createBall(String matchId, CreateBallRequest request) {
        // 1. Lock the match row for serialized seq allocation and atomic summary update
        Match match = matchRepository.findByIdForUpdate(matchId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Match not found"
                ));

        // 2. Validate delivery payload and compute authoritative scoring outcome
        BallScoringRules.ScoringOutcome outcome = BallScoringRules.evaluate(request);

        // 3. Validate innings progression, wicket cap, and over number consistency
        int currentInnings = match.getCurrentInnings() != null ? match.getCurrentInnings() : 1;
        int currentRuns = match.getTotalRuns() != null ? match.getTotalRuns() : 0;
        int currentWickets = match.getWickets() != null ? match.getWickets() : 0;
        int currentLegalBalls = match.getLegalBalls() != null ? match.getLegalBalls() : 0;

        int requestedInnings = request.innings();
        if (requestedInnings == currentInnings + 1) {
            currentInnings = requestedInnings;
            currentRuns = 0;
            currentWickets = 0;
            currentLegalBalls = 0;
        } else if (requestedInnings != currentInnings) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid innings " + requestedInnings + " for current innings " + currentInnings
            );
        }

        if (currentWickets >= BallScoringRules.MAX_WICKETS_PER_INNINGS) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Innings is already all out (10 wickets)"
            );
        }

        int expectedOver = currentLegalBalls / BallScoringRules.BALLS_PER_OVER;
        if (request.overNumber() != expectedOver) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Expected overNumber " + expectedOver + " but received " + request.overNumber()
            );
        }

        // 4. Allocate the next per-match sequence number (increments for ALL deliveries)
        long latestSeq = ballRepository
                .findTopByMatchIdOrderBySeqDesc(matchId)
                .map(Ball::getSeq)
                .orElse(0L);
        long nextSeq = latestSeq + 1;

        // 5. Persist the ball event
        Ball ball = new Ball();
        ball.setMatchId(matchId);
        ball.setSeq(nextSeq);
        ball.setInnings(currentInnings);
        ball.setOverNumber(request.overNumber());
        ball.setBatterRuns(outcome.batterRuns());
        ball.setExtraRuns(outcome.extraRuns());
        ball.setTotalRuns(outcome.totalRuns());
        ball.setWicket(outcome.wicket());
        ball.setLegalDelivery(outcome.legalDelivery());
        ball.setExtraType(outcome.extraTypeForPersistence());
        ball.setCommentary(request.commentary());

        Ball savedBall = ballRepository.save(ball);

        // 6. Atomically update the match summary inside the same transaction
        match.setCurrentInnings(currentInnings);
        match.setTotalRuns(currentRuns + outcome.totalRuns());
        match.setWickets(currentWickets + (outcome.wicket() ? 1 : 0));
        match.setLegalBalls(currentLegalBalls + (outcome.legalDelivery() ? 1 : 0));
        matchRepository.save(match);

        return toResponse(savedBall);
    }

    public static BallResponse toResponse(Ball ball) {
        return new BallResponse(
                ball.getSeq(),
                ball.getInnings(),
                ball.getOverNumber(),
                ball.getBatterRuns(),
                ball.getExtraRuns(),
                ball.getTotalRuns(),
                ball.isWicket(),
                ball.isLegalDelivery(),
                ball.getExtraType(),
                ball.getCommentary(),
                ball.getCreatedAt()
        );
    }
}
