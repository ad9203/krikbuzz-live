package krikbuzz_backend.service;

import krikbuzz_backend.config.PersistedTimestampConfig;
import krikbuzz_backend.dto.CreatePredictionRequest;
import krikbuzz_backend.dto.LeaderboardEntryResponse;
import krikbuzz_backend.dto.PredictionResponse;
import krikbuzz_backend.dto.PredictionUpdateMessage;
import krikbuzz_backend.entity.*;
import krikbuzz_backend.realtime.PredictionSettledEvent;
import krikbuzz_backend.repository.BallRepository;
import krikbuzz_backend.repository.MatchCycleResultRepository;
import krikbuzz_backend.repository.MatchRepository;
import krikbuzz_backend.repository.PredictionRepository;
import krikbuzz_backend.repository.UserRepository;
import krikbuzz_backend.security.AuthenticatedUser;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.*;

@Service
public class PredictionService {

    private final PredictionRepository predictionRepository;
    private final MatchRepository matchRepository;
    private final MatchCycleResultRepository matchCycleResultRepository;
    private final BallRepository ballRepository;
    private final UserRepository userRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock persistedTimestampClock;
    private final int oversPerInnings;

    public PredictionService(
            PredictionRepository predictionRepository,
            MatchRepository matchRepository,
            MatchCycleResultRepository matchCycleResultRepository,
            BallRepository ballRepository,
            UserRepository userRepository,
            ApplicationEventPublisher eventPublisher,
            @Qualifier(PersistedTimestampConfig.BEAN_NAME) Clock persistedTimestampClock,
            @Value("${app.simulator.overs-per-innings:20}") int oversPerInnings) {
        this.predictionRepository = predictionRepository;
        this.matchRepository = matchRepository;
        this.matchCycleResultRepository = matchCycleResultRepository;
        this.ballRepository = ballRepository;
        this.userRepository = userRepository;
        this.eventPublisher = eventPublisher;
        this.persistedTimestampClock = persistedTimestampClock;
        this.oversPerInnings = Math.max(1, oversPerInnings);
    }

    @Transactional
    public PredictionResponse submitPrediction(
            String matchId,
            CreatePredictionRequest request,
            AuthenticatedUser actor) {
        if (actor == null || actor.id() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        if (actor.role() != Role.FAN) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only FAN users can submit predictions");
        }

        // Lock the match row so over-start locking and prediction submission cannot race.
        Match match = matchRepository.findByIdForUpdate(matchId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Match not found"));

        PredictionBucket bucket = PredictionBucket.fromCode(request.bucket());
        int targetInnings = request.innings();
        int targetOver = request.over();

        if (targetInnings < 1 || targetInnings > BallScoringRules.MAX_INNINGS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "innings must be 1 or 2");
        }
        if (targetOver < 0 || targetOver >= oversPerInnings) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "over must be between 0 and " + (oversPerInnings - 1)
            );
        }

        int currentCycle = match.getCurrentCycle();
        int currentInnings = match.getCurrentInnings() != null ? match.getCurrentInnings() : 1;
        int currentRuns = match.getTotalRuns() != null ? match.getTotalRuns() : 0;
        int currentWickets = match.getWickets() != null ? match.getWickets() : 0;
        int currentLegalBalls = match.getLegalBalls() != null ? match.getLegalBalls() : 0;
        int maxLegalBalls = oversPerInnings * BallScoringRules.BALLS_PER_OVER;

        if (matchCycleResultRepository.existsByMatchIdAndCycle(matchId, currentCycle)) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Predictions are locked: cycle " + currentCycle + " has already ended"
            );
        }

        if (targetInnings < currentInnings) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Predictions are locked: innings " + targetInnings + " has already ended"
            );
        }

        if (targetInnings == currentInnings) {
            Integer target = null;
            if (currentInnings == BallScoringRules.MAX_INNINGS) {
                BallRepository.InningsAggregate innings1Agg = ballRepository.summarizeInnings(matchId, currentCycle, 1);
                if (innings1Agg.ballCount() > 0) {
                    target = Math.toIntExact(innings1Agg.runs()) + 1;
                }
            }
            MatchResultCalculator.InningsCompletion completion = MatchResultCalculator.evaluateCompletion(
                    currentInnings, currentRuns, currentWickets, currentLegalBalls, maxLegalBalls, target
            );
            if (completion.targetReached()) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Predictions are locked: target has been reached"
                );
            }
            if (completion.inningsEnded()) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Predictions are locked: innings " + targetInnings + " has already ended"
                );
            }

            int currentLegalOver = currentLegalBalls / BallScoringRules.BALLS_PER_OVER;
            boolean overHasBall = ballRepository.existsByMatchIdAndCycleAndInningsAndOverNumber(
                    matchId, currentCycle, targetInnings, targetOver
            );
            if (targetOver < currentLegalOver || overHasBall) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Predictions are locked: over " + targetOver + " has already started"
                );
            }
        }

        if (predictionRepository.existsByMatchIdAndCycleAndInningsAndOverNumberAndUserId(
                matchId, currentCycle, targetInnings, targetOver, actor.id())) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "You have already submitted a prediction for this over"
            );
        }

        Prediction prediction = new Prediction();
        prediction.setMatchId(matchId);
        prediction.setUserId(actor.id());
        prediction.setCycle(currentCycle);
        prediction.setInnings(targetInnings);
        prediction.setOverNumber(targetOver);
        prediction.setBucket(bucket.getCode());
        prediction.setPoints(0);
        prediction.setStatus(PredictionStatus.PENDING);
        prediction.setCreatedAt(LocalDateTime.now(persistedTimestampClock));

        try {
            Prediction saved = predictionRepository.saveAndFlush(prediction);
            return toResponse(saved);
        } catch (DataIntegrityViolationException ex) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "You have already submitted a prediction for this over"
            );
        }
    }

    /**
     * Idempotently settles all PENDING predictions for a completed (or innings-ended partial) over.
     * Caller should hold the match lock transaction when invoked alongside ball persistence.
     */
    @Transactional
    public int settleOver(String matchId, int cycle, int innings, int overNumber) {
        List<Prediction> pending = predictionRepository
                .findByMatchIdAndCycleAndInningsAndOverNumberAndStatus(
                        matchId, cycle, innings, overNumber, PredictionStatus.PENDING
                );

        List<Ball> overBalls = ballRepository
                .findByMatchIdAndCycleAndInningsAndOverNumberOrderBySeqAsc(
                        matchId, cycle, innings, overNumber
                );
        int actualRuns = overBalls.stream()
                .mapToInt(b -> b.getTotalRuns() != null ? b.getTotalRuns() : 0)
                .sum();
        PredictionBucket actualBucket = PredictionBucket.fromRuns(actualRuns);

        int settledCount = 0;
        if (!pending.isEmpty()) {
            LocalDateTime now = LocalDateTime.now(persistedTimestampClock);
            for (Prediction prediction : pending) {
                PredictionBucket selected = PredictionBucket.fromCode(prediction.getBucket());
                int points = PredictionBucket.calculatePoints(selected, actualBucket);
                prediction.setActualRuns(actualRuns);
                prediction.setActualBucket(actualBucket.getCode());
                prediction.setPoints(points);
                prediction.setStatus(PredictionStatus.SETTLED);
                prediction.setSettledAt(now);
                settledCount++;
            }
            predictionRepository.saveAllAndFlush(pending);
        }

        // Notify live clients AFTER_COMMIT so prediction & leaderboard UIs stay fresh.
        eventPublisher.publishEvent(new PredictionSettledEvent(
                PredictionUpdateMessage.of(
                        matchId, cycle, innings, overNumber, actualRuns, actualBucket.getCode(), settledCount
                )
        ));

        return settledCount;
    }

    /**
     * Idempotently marks PENDING predictions for unplayed future overs in an ended innings as VOID.
     * Caller should hold the match lock transaction alongside ball persistence.
     */
    @Transactional
    public int voidUnplayedOvers(String matchId, int cycle, int innings, int lastPlayedOver) {
        List<Prediction> unplayed = predictionRepository
                .findByMatchIdAndCycleAndInningsAndOverNumberGreaterThanAndStatus(
                        matchId, cycle, innings, lastPlayedOver, PredictionStatus.PENDING
                );
        if (unplayed.isEmpty()) {
            return 0;
        }
        LocalDateTime now = LocalDateTime.now(persistedTimestampClock);
        for (Prediction prediction : unplayed) {
            prediction.setStatus(PredictionStatus.VOID);
            prediction.setPoints(0);
            prediction.setActualRuns(null);
            prediction.setActualBucket(null);
            prediction.setSettledAt(now);
        }
        predictionRepository.saveAllAndFlush(unplayed);
        return unplayed.size();
    }

    @Transactional(readOnly = true)
    public List<PredictionResponse> getMyPredictions(String matchId, Long userId) {
        if (!matchRepository.existsById(matchId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Match not found");
        }
        return predictionRepository
                .findByMatchIdAndUserIdOrderByCreatedAtDescIdDesc(matchId, userId)
                .stream()
                .map(PredictionService::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<LeaderboardEntryResponse> getLeaderboard(String matchId) {
        if (!matchRepository.existsById(matchId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Match not found");
        }

        List<Prediction> predictions = predictionRepository.findByMatchId(matchId);
        if (predictions.isEmpty()) {
            return List.of();
        }

        Map<Long, UserStats> statsByUser = new HashMap<>();
        for (Prediction p : predictions) {
            if (p.getStatus() == PredictionStatus.VOID) {
                continue;
            }
            UserStats stats = statsByUser.computeIfAbsent(p.getUserId(), id -> new UserStats());
            stats.predictionsCount++;
            if (p.getStatus() == PredictionStatus.SETTLED) {
                int pts = p.getPoints() != null ? p.getPoints() : 0;
                stats.totalPoints += pts;
                if (pts == 10) {
                    stats.exactCount++;
                }
            }
        }

        Map<Long, String> displayNames = new HashMap<>();
        for (User user : userRepository.findAllById(statsByUser.keySet())) {
            displayNames.put(user.getId(), user.getName());
        }

        List<Map.Entry<Long, UserStats>> sorted = new ArrayList<>(statsByUser.entrySet());
        sorted.sort(Comparator
                .<Map.Entry<Long, UserStats>>comparingInt(e -> e.getValue().totalPoints).reversed()
                .thenComparing(Comparator.<Map.Entry<Long, UserStats>>comparingInt(e -> e.getValue().exactCount).reversed())
                .thenComparing(e -> displayNames.getOrDefault(e.getKey(), "").toLowerCase(Locale.ROOT))
                .thenComparingLong(Map.Entry::getKey));

        List<LeaderboardEntryResponse> result = new ArrayList<>(sorted.size());
        for (int i = 0; i < sorted.size(); i++) {
            var entry = sorted.get(i);
            Long userId = entry.getKey();
            UserStats s = entry.getValue();
            result.add(new LeaderboardEntryResponse(
                    i + 1,
                    userId,
                    displayNames.getOrDefault(userId, "Fan"),
                    s.totalPoints,
                    s.predictionsCount,
                    s.exactCount
            ));
        }
        return result;
    }

    private static class UserStats {
        int totalPoints = 0;
        int predictionsCount = 0;
        int exactCount = 0;
    }

    public static PredictionResponse toResponse(Prediction prediction) {
        return new PredictionResponse(
                prediction.getId(),
                prediction.getMatchId(),
                prediction.getCycle(),
                prediction.getInnings(),
                prediction.getOverNumber(),
                prediction.getBucket(),
                prediction.getStatus().name(),
                prediction.getActualRuns(),
                prediction.getActualBucket(),
                prediction.getPoints() != null ? prediction.getPoints() : 0,
                prediction.getCreatedAt(),
                prediction.getSettledAt()
        );
    }
}
