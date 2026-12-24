
package krikbuzz_backend.service;

import krikbuzz_backend.dto.MatchResponse;
import krikbuzz_backend.entity.Match;
import krikbuzz_backend.repository.MatchRepository;

import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class MatchService {

    private final MatchRepository matchRepository;

    public MatchService(MatchRepository matchRepository) {
        this.matchRepository = matchRepository;
    }

    public List<MatchResponse> getAllMatches() {

        List<Match> matches = matchRepository.findAll();

        return matches.stream()
                .map(match -> new MatchResponse(
                        match.getId(),
                        match.getTeamA(),
                        match.getTeamB(),
                        match.getStatus(),
                        match.getCurrentInnings(),
                        match.getTotalRuns(),
                        match.getWickets(),
                        match.getLegalBalls()
                ))
                .toList();
    }
}
