package krikbuzz_backend.service;

import krikbuzz_backend.config.PersistedTimestampConfig;
import krikbuzz_backend.dto.BallEventMessage;
import krikbuzz_backend.dto.BallHistoryResponse;
import krikbuzz_backend.dto.BallResponse;
import krikbuzz_backend.dto.CreateBallRequest;
import krikbuzz_backend.dto.CycleStartedEventMessage;
import krikbuzz_backend.dto.MatchCycleResultResponse;
import krikbuzz_backend.dto.MatchResultEventMessage;
import krikbuzz_backend.entity.Ball;
import krikbuzz_backend.entity.Match;
import krikbuzz_backend.entity.MatchCycleResult;
import krikbuzz_backend.realtime.BallCommittedEvent;
import krikbuzz_backend.repository.BallRepository;
import krikbuzz_backend.repository.MatchCycleResultRepository;
import krikbuzz_backend.repository.MatchRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

@Service
public class BallService {

    private final BallRepository ballRepository;
    private final MatchRepository matchRepository;
    private final MatchCycleResultRepository matchCycleResultRepository;
    private final PredictionService predictionService;
    private final BallCommentaryPersistenceService commentaryPersistenceService;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock persistedTimestampClock;
    private final int oversPerInnings;

    public BallService(
            BallRepository ballRepository,
            MatchRepository matchRepository,
            MatchCycleResultRepository matchCycleResultRepository,
            PredictionService predictionService,
            BallCommentaryPersistenceService commentaryPersistenceService,
            ApplicationEventPublisher eventPublisher,
            @Qualifier(PersistedTimestampConfig.BEAN_NAME) Clock persistedTimestampClock,
            @Value("${app.simulator.overs-per-innings:20}") int oversPerInnings) {
        this.ballRepository = ballRepository;
        this.matchRepository = matchRepository;
        this.matchCycleResultRepository = matchCycleResultRepository;
        this.predictionService = predictionService;
        this.commentaryPersistenceService = commentaryPersistenceService;
        this.eventPublisher = eventPublisher;
        this.persistedTimestampClock = persistedTimestampClock;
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

    @Transactional(readOnly = true)
    public List<MatchCycleResultResponse> getCycleResults(String matchId, int limit) {
        if (!matchRepository.existsById(matchId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Match not found");
        }
        int boundedLimit = Math.max(1, Math.min(limit, 100));
        return matchCycleResultRepository
                .findByMatchIdOrderByCycleDesc(matchId, PageRequest.of(0, boundedLimit))
                .stream()
                .map(MatchCycleResultResponse::fromEntity)
                .toList();
    }

    @Transactional
    public BallResponse createBall(String matchId, CreateBallRequest request) {
        // 1. Lock the match row for serialized seq allocation and atomic summary update
        Match match = matchRepository.findByIdForUpdate(matchId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Match not found"
                ));

        return applyBall(match, request, null, oversPerInnings);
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

        int effectiveOvers = Math.max(1, oversPerInnings);
        int maxLegalBalls = effectiveOvers * BallScoringRules.BALLS_PER_OVER;
        int currentCycle = match.getCurrentCycle();
        int currentInnings = match.getCurrentInnings() != null ? match.getCurrentInnings() : 1;
        int currentRuns = match.getTotalRuns() != null ? match.getTotalRuns() : 0;
        int currentWickets = match.getWickets() != null ? match.getWickets() : 0;
        int currentLegalBalls = match.getLegalBalls() != null ? match.getLegalBalls() : 0;

        Integer target = null;
        BallRepository.InningsAggregate innings1Agg = null;
        boolean resultAlreadyExists = false;
        if (currentInnings == BallScoringRules.MAX_INNINGS) {
            innings1Agg = ballRepository.summarizeInnings(matchId, currentCycle, 1);
            if (innings1Agg.ballCount() > 0) {
                target = Math.toIntExact(innings1Agg.runs()) + 1;
            }
            resultAlreadyExists = matchCycleResultRepository.existsByMatchIdAndCycle(matchId, currentCycle);
        }

        MatchResultCalculator.InningsCompletion preCompletion = MatchResultCalculator.evaluateCompletion(
                currentInnings, currentRuns, currentWickets, currentLegalBalls, maxLegalBalls, target
        );
        boolean inningsComplete = preCompletion.inningsEnded() || resultAlreadyExists;

        CycleStartedEventMessage cycleStarted = null;
        if (inningsComplete) {
            if (currentInnings == 1) {
                currentInnings = 2;
            } else {
                // Ensure a completed legacy innings 2 has its durable result recorded before rollover.
                if (!resultAlreadyExists && innings1Agg != null && innings1Agg.ballCount() > 0) {
                    long latestSeq = ballRepository.findTopByMatchIdOrderBySeqDesc(matchId)
                            .map(Ball::getSeq).orElse(0L);
                    MatchCycleResult legacyResult = MatchResultCalculator.buildEntity(
                            match,
                            currentCycle,
                            Math.toIntExact(innings1Agg.runs()),
                            Math.toIntExact(innings1Agg.wickets()),
                            Math.toIntExact(innings1Agg.legalBalls()),
                            currentRuns,
                            currentWickets,
                            currentLegalBalls,
                            preCompletion.endReason(),
                            latestSeq,
                            LocalDateTime.now(persistedTimestampClock)
                    );
                    matchCycleResultRepository.saveAndFlush(legacyResult);
                }

                // Innings 2 complete: loop into a fresh cycle without deleting prior balls or results.
                int previousCycle = currentCycle;
                currentCycle += 1;
                currentInnings = 1;
                match.setCurrentCycle(currentCycle);
                match.setCurrentInnings(1);
                match.setTotalRuns(0);
                match.setWickets(0);
                match.setLegalBalls(0);
                cycleStarted = CycleStartedEventMessage.of(matchId, currentCycle, previousCycle);
            }
            currentLegalBalls = 0;
        }

        int targetOver = currentLegalBalls / BallScoringRules.BALLS_PER_OVER;
        CreateBallRequest request = requestSupplier.apply(
                new SimulatedState(currentCycle, currentInnings, targetOver)
        );
        return applyBall(match, request, cycleStarted, effectiveOvers);
    }

    public record SimulatedState(int cycle, int innings, int overNumber) {}

    private BallResponse applyBall(
            Match match,
            CreateBallRequest request,
            CycleStartedEventMessage cycleStarted,
            int effectiveOversPerInnings) {
        // Validate delivery payload and compute authoritative scoring outcome
        BallScoringRules.ScoringOutcome outcome = BallScoringRules.evaluate(request);

        int maxLegalBalls = Math.max(1, effectiveOversPerInnings) * BallScoringRules.BALLS_PER_OVER;
        int currentCycle = match.getCurrentCycle();
        int currentInnings = match.getCurrentInnings() != null ? match.getCurrentInnings() : 1;
        int currentRuns = match.getTotalRuns() != null ? match.getTotalRuns() : 0;
        int currentWickets = match.getWickets() != null ? match.getWickets() : 0;
        int currentLegalBalls = match.getLegalBalls() != null ? match.getLegalBalls() : 0;

        int requestedInnings = request.innings();
        if (requestedInnings == currentInnings + 1 && requestedInnings <= BallScoringRules.MAX_INNINGS) {
            MatchResultCalculator.InningsCompletion previousInningsCompletion =
                    MatchResultCalculator.evaluateCompletion(
                            currentInnings, currentRuns, currentWickets, currentLegalBalls, maxLegalBalls, null
                    );
            if (!previousInningsCompletion.inningsEnded()) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Cannot start innings " + requestedInnings + " before innings " + currentInnings + " has ended"
                );
            }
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

        // Efficient scalar aggregate strictly for (matchId, currentCycle, innings=1) when chasing
        BallRepository.InningsAggregate innings1Agg = null;
        Integer target = null;
        if (currentInnings == BallScoringRules.MAX_INNINGS) {
            if (matchCycleResultRepository.existsByMatchIdAndCycle(match.getId(), currentCycle)) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Cycle " + currentCycle + " is already complete; match result has been recorded"
                );
            }
            innings1Agg = ballRepository.summarizeInnings(match.getId(), currentCycle, 1);
            if (innings1Agg.ballCount() > 0) {
                target = Math.toIntExact(innings1Agg.runs()) + 1;
            }
        }

        MatchResultCalculator.InningsCompletion beforeCompletion = MatchResultCalculator.evaluateCompletion(
                currentInnings, currentRuns, currentWickets, currentLegalBalls, maxLegalBalls, target
        );
        if (beforeCompletion.targetReached()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Innings is already complete: target has been reached"
            );
        }
        if (beforeCompletion.allOut()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Innings is already all out (10 wickets)"
            );
        }
        if (beforeCompletion.oversExhausted()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Innings is already complete (" + effectiveOversPerInnings + " overs completed)"
            );
        }

        int expectedOver = currentLegalBalls / BallScoringRules.BALLS_PER_OVER;
        if (request.overNumber() != expectedOver) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Expected overNumber " + expectedOver + " but received " + request.overNumber()
            );
        }

        int newTotalRuns = currentRuns + outcome.totalRuns();
        int newLegalBalls = currentLegalBalls + (outcome.legalDelivery() ? 1 : 0);
        int newWickets = currentWickets + (outcome.wicket() ? 1 : 0);

        if (currentInnings == BallScoringRules.MAX_INNINGS
                && target != null
                && newTotalRuns >= target
                && outcome.wicket()
                && newWickets >= BallScoringRules.MAX_WICKETS_PER_INNINGS) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid delivery: cannot reach the target and lose the 10th wicket on the same ball"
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
        ball.setCreatedAt(LocalDateTime.now(persistedTimestampClock));

        Ball savedBall = ballRepository.save(ball);

        // Atomically update the match summary inside the same transaction
        match.setCurrentCycle(currentCycle);
        match.setCurrentInnings(currentInnings);
        match.setTotalRuns(newTotalRuns);
        match.setWickets(newWickets);
        match.setLegalBalls(newLegalBalls);
        Match savedMatch = matchRepository.save(match);

        MatchResultCalculator.InningsCompletion afterCompletion = MatchResultCalculator.evaluateCompletion(
                currentInnings, newTotalRuns, newWickets, newLegalBalls, maxLegalBalls, target
        );

        // Persist durable MatchCycleResult atomically in the same transaction as the deciding ball.
        MatchResultEventMessage matchResultEvent = null;
        if (currentInnings == BallScoringRules.MAX_INNINGS
                && afterCompletion.inningsEnded()
                && innings1Agg != null
                && innings1Agg.ballCount() > 0
                && !matchCycleResultRepository.existsByMatchIdAndCycle(match.getId(), currentCycle)) {
            MatchCycleResult resultEntity = MatchResultCalculator.buildEntity(
                    savedMatch,
                    currentCycle,
                    Math.toIntExact(innings1Agg.runs()),
                    Math.toIntExact(innings1Agg.wickets()),
                    Math.toIntExact(innings1Agg.legalBalls()),
                    newTotalRuns,
                    newWickets,
                    newLegalBalls,
                    afterCompletion.endReason(),
                    savedBall.getSeq(),
                    LocalDateTime.now(persistedTimestampClock)
            );
            MatchCycleResult savedResult = matchCycleResultRepository.saveAndFlush(resultEntity);
            matchResultEvent = MatchResultEventMessage.fromEntity(savedResult);
        }

        // Coordinated AFTER_COMMIT publication published before PredictionSettledEvent so live clients
        // receive: cycle_started (if rollover) -> ball -> match_result -> prediction_update.
        eventPublisher.publishEvent(new BallCommittedEvent(
                BallEventMessage.fromBallAndMatch(savedBall, savedMatch),
                matchResultEvent,
                cycleStarted
        ));

        // Void unplayed future overs in the ended innings BEFORE settling its final over so
        // the AFTER_COMMIT prediction_update event sees both settled and voided rows committed.
        if (afterCompletion.inningsEnded()) {
            predictionService.voidUnplayedOvers(match.getId(), currentCycle, currentInnings, request.overNumber());
        }

        // Settle predictions atomically when an over completes OR innings ends (including mid-over chase win).
        boolean overCompleted = outcome.legalDelivery()
                && newLegalBalls > 0
                && (newLegalBalls % BallScoringRules.BALLS_PER_OVER == 0);
        if (overCompleted || afterCompletion.inningsEnded()) {
            predictionService.settleOver(match.getId(), currentCycle, currentInnings, request.overNumber());
        }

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
                ball.getCreatedAt(),
                ball.getCycle()
        );
    }
}
