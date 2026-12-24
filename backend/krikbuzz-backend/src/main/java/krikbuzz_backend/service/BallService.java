package krikbuzz_backend.service;

import krikbuzz_backend.dto.BallEventMessage;
import krikbuzz_backend.dto.BallHistoryResponse;
import krikbuzz_backend.dto.BallResponse;
import krikbuzz_backend.dto.CreateBallRequest;
import krikbuzz_backend.entity.Ball;
import krikbuzz_backend.entity.Match;
import krikbuzz_backend.realtime.BallCommittedEvent;
import krikbuzz_backend.repository.BallRepository;
import krikbuzz_backend.repository.MatchRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

@Service
public class BallService {

    private final BallRepository ballRepository;
    private final MatchRepository matchRepository;
    private final PredictionService predictionService;
    private final BallCommentaryPersistenceService commentaryPersistenceService;
    private final ApplicationEventPublisher eventPublisher;
    private final int oversPerInnings;

    public BallService(
            BallRepository ballRepository,
            MatchRepository matchRepository,
            PredictionService predictionService,
            BallCommentaryPersistenceService commentaryPersistenceService,
            ApplicationEventPublisher eventPublisher,
            @Value("${app.simulator.overs-per-innings:20}") int oversPerInnings) {
        this.ballRepository = ballRepository;
        this.matchRepository = matchRepository;
        this.predictionService = predictionService;
        this.commentaryPersistenceService = commentaryPersistenceService;
        this.eventPublisher = eventPublisher;
        this.oversPerInnings = Math.max(1, oversPerInnings);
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

        List<Ball> balls = ballRepository.findByMatchIdAndSeqGreaterThanOrderBySeqAsc(matchId, since);
        Map<Long, String> aiCommentary = commentaryPersistenceService.getCompletedCommentaryBySeq(
                matchId,
                balls.stream().map(Ball::getSeq).toList()
        );
        List<BallResponse> responses = balls.stream()
                .map(ball -> toResponse(ball, aiCommentary.get(ball.getSeq())))
                .toList();

        return new BallHistoryResponse(responses);
    }

    @Transactional(readOnly = true)
    public long getLatestSeq(String matchId) {
        return ballRepository
                .findTopByMatchIdOrderBySeqDesc(matchId)
                .map(Ball::getSeq)
                .orElse(0L);
    }

    @Transactional(readOnly = true)
    public ReplaySnapshot getReplaySnapshot(String matchId, long since) {
        long snapshotSeq = getLatestSeq(matchId);
        List<BallEventMessage> events;
        if (snapshotSeq > since) {
            List<Ball> replayBalls = ballRepository
                    .findByMatchIdAndSeqGreaterThanAndSeqLessThanEqualOrderBySeqAsc(matchId, since, snapshotSeq);
            Map<Long, String> aiCommentary = commentaryPersistenceService.getCompletedCommentaryBySeq(
                    matchId,
                    replayBalls.stream().map(Ball::getSeq).toList()
            );
            events = replayBalls.stream()
                    .map(ball -> BallEventMessage.fromReplayBallWithCommentary(ball, aiCommentary.get(ball.getSeq())))
                    .toList();
        } else {
            events = List.of();
        }
        return new ReplaySnapshot(snapshotSeq, events);
    }

    public record ReplaySnapshot(long snapshotSeq, List<BallEventMessage> events) {}

    @Transactional
    public BallResponse createBall(String matchId, CreateBallRequest request) {
        // 1. Lock the match row for serialized seq allocation and atomic summary update
        Match match = matchRepository.findByIdForUpdate(matchId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Match not found"
                ));

        return applyBall(match, request);
    }

    /**
     * Atomically locks the match, transitions innings (1 -> 2) or cycle (after innings 2 completes),
     * generates a delivery via the provided callback, and persists ball + match summary in ONE transaction.
     */
    @Transactional
    public BallResponse createSimulatedBall(
            String matchId,
            int oversPerInnings,
            Function<SimulatedState, CreateBallRequest> requestSupplier) {
        Match match = matchRepository.findByIdForUpdate(matchId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Match not found"
                ));

        int maxLegalBalls = Math.max(1, oversPerInnings) * BallScoringRules.BALLS_PER_OVER;
        int currentCycle = match.getCurrentCycle();
        int currentInnings = match.getCurrentInnings() != null ? match.getCurrentInnings() : 1;
        int currentWickets = match.getWickets() != null ? match.getWickets() : 0;
        int currentLegalBalls = match.getLegalBalls() != null ? match.getLegalBalls() : 0;

        boolean inningsComplete = currentWickets >= BallScoringRules.MAX_WICKETS_PER_INNINGS
                || currentLegalBalls >= maxLegalBalls;

        if (inningsComplete) {
            if (currentInnings == 1) {
                currentInnings = 2;
            } else {
                // Innings 2 complete: loop into a fresh cycle without deleting prior balls.
                currentCycle += 1;
                currentInnings = 1;
                match.setCurrentCycle(currentCycle);
                match.setCurrentInnings(1);
                match.setTotalRuns(0);
                match.setWickets(0);
                match.setLegalBalls(0);
            }
            currentLegalBalls = 0;
        }

        int targetOver = currentLegalBalls / BallScoringRules.BALLS_PER_OVER;
        CreateBallRequest request = requestSupplier.apply(
                new SimulatedState(currentCycle, currentInnings, targetOver)
        );
        return applyBall(match, request);
    }

    public record SimulatedState(int cycle, int innings, int overNumber) {}

    private BallResponse applyBall(Match match, CreateBallRequest request) {
        // Validate delivery payload and compute authoritative scoring outcome
        BallScoringRules.ScoringOutcome outcome = BallScoringRules.evaluate(request);

        int currentCycle = match.getCurrentCycle();
        int currentInnings = match.getCurrentInnings() != null ? match.getCurrentInnings() : 1;
        int currentRuns = match.getTotalRuns() != null ? match.getTotalRuns() : 0;
        int currentWickets = match.getWickets() != null ? match.getWickets() : 0;
        int currentLegalBalls = match.getLegalBalls() != null ? match.getLegalBalls() : 0;

        int requestedInnings = request.innings();
        if (requestedInnings == currentInnings + 1 && requestedInnings <= BallScoringRules.MAX_INNINGS) {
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

        // Allocate the next globally increasing per-match sequence number (all deliveries)
        long latestSeq = ballRepository
                .findTopByMatchIdOrderBySeqDesc(match.getId())
                .map(Ball::getSeq)
                .orElse(0L);
        long nextSeq = latestSeq + 1;

        // Persist the ball event
        Ball ball = new Ball();
        ball.setMatchId(match.getId());
        ball.setSeq(nextSeq);
        ball.setCycle(currentCycle);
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

        // Atomically update the match summary inside the same transaction
        int newLegalBalls = currentLegalBalls + (outcome.legalDelivery() ? 1 : 0);
        int newWickets = currentWickets + (outcome.wicket() ? 1 : 0);
        match.setCurrentCycle(currentCycle);
        match.setCurrentInnings(currentInnings);
        match.setTotalRuns(currentRuns + outcome.totalRuns());
        match.setWickets(newWickets);
        match.setLegalBalls(newLegalBalls);
        Match savedMatch = matchRepository.save(match);

        // Settle predictions atomically when an over completes or innings ends early.
        boolean overCompleted = outcome.legalDelivery()
                && newLegalBalls > 0
                && (newLegalBalls % BallScoringRules.BALLS_PER_OVER == 0);
        boolean inningsEnded = newWickets >= BallScoringRules.MAX_WICKETS_PER_INNINGS
                || newLegalBalls >= oversPerInnings * BallScoringRules.BALLS_PER_OVER;
        if (overCompleted || inningsEnded) {
            predictionService.settleOver(match.getId(), currentCycle, currentInnings, request.overNumber());
        }

        // Published strictly after transaction commit by BallWebSocketHub
        eventPublisher.publishEvent(new BallCommittedEvent(
                BallEventMessage.fromBallAndMatch(savedBall, savedMatch)
        ));

        return toResponse(savedBall);
    }

    public static BallResponse toResponse(Ball ball) {
        return toResponse(ball, null);
    }

    public static BallResponse toResponse(Ball ball, String commentaryOverride) {
        String commentary = (commentaryOverride != null && !commentaryOverride.isBlank())
                ? commentaryOverride
                : ball.getCommentary();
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
                commentary,
                ball.getCreatedAt()
        );
    }
}
