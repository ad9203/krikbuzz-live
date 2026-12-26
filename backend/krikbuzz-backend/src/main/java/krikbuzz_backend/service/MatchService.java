package krikbuzz_backend.service;

import krikbuzz_backend.dto.MatchResponse;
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
public class MatchService {

    private final MatchRepository matchRepository;
    private final BallRepository ballRepository;

    public MatchService(MatchRepository matchRepository, BallRepository ballRepository) {
        this.matchRepository = matchRepository;
        this.ballRepository = ballRepository;
    }

    @Transactional(readOnly = true)
    public List<MatchResponse> getAllMatches() {
        return matchRepository.findAll().stream()
                .map(MatchService::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public void requireMatchExists(String matchId) {
        if (!matchRepository.existsById(matchId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Match not found");
        }
    }

    /**
     * Recomputes a match's persisted summary fields from its persisted balls
     * for the match's current innings. Idempotent and safe to run on startup.
     */
    @Transactional
    public boolean reconcileMatchSummary(String matchId) {
        Match match = matchRepository.findByIdForUpdate(matchId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Match not found"
                ));

        int cycle = match.getCurrentCycle();
        int innings = match.getCurrentInnings() != null ? match.getCurrentInnings() : 1;
        List<Ball> inningsBalls = ballRepository
                .findByMatchIdAndCycleAndInningsOrderBySeqAsc(matchId, cycle, innings);

        int expectedRuns = 0;
        int expectedWickets = 0;
        int expectedLegalBalls = 0;
        for (Ball ball : inningsBalls) {
            expectedRuns += ball.getTotalRuns() != null ? ball.getTotalRuns() : 0;
            if (ball.isWicket()) {
                expectedWickets += 1;
            }
            if (ball.isLegalDelivery()) {
                expectedLegalBalls += 1;
            }
        }

        int currentRuns = match.getTotalRuns() != null ? match.getTotalRuns() : 0;
        int currentWickets = match.getWickets() != null ? match.getWickets() : 0;
        int currentLegalBalls = match.getLegalBalls() != null ? match.getLegalBalls() : 0;

        if (match.getCurrentInnings() == null
                || currentRuns != expectedRuns
                || currentWickets != expectedWickets
                || currentLegalBalls != expectedLegalBalls) {
            match.setCurrentCycle(cycle);
            match.setCurrentInnings(innings);
            match.setTotalRuns(expectedRuns);
            match.setWickets(expectedWickets);
            match.setLegalBalls(expectedLegalBalls);
            matchRepository.save(match);
            return true;
        }
        return false;
    }

    @Transactional
    public int reconcileAllMatches() {
        int updated = 0;
        List<String> matchIds = matchRepository.findAll().stream()
                .map(Match::getId)
                .toList();
        for (String matchId : matchIds) {
            if (reconcileMatchSummary(matchId)) {
                updated++;
            }
        }
        return updated;
    }

    public static MatchResponse toResponse(Match match) {
        int currentInnings = match.getCurrentInnings() != null ? match.getCurrentInnings() : 1;
        int totalRuns = match.getTotalRuns() != null ? match.getTotalRuns() : 0;
        int wickets = match.getWickets() != null ? match.getWickets() : 0;
        int legalBalls = match.getLegalBalls() != null ? match.getLegalBalls() : 0;
        return new MatchResponse(
                match.getId(),
                match.getTeamA(),
                match.getTeamB(),
                match.getStatus(),
                currentInnings,
                totalRuns,
                wickets,
                legalBalls,
                BallScoringRules.formatOvers(legalBalls),
                BallScoringRules.calculateRunRate(totalRuns, legalBalls),
                match.getCurrentCycle()
        );
    }
}
