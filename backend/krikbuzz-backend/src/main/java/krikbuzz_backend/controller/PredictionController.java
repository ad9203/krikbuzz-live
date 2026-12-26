package krikbuzz_backend.controller;

import jakarta.validation.Valid;
import krikbuzz_backend.dto.CreatePredictionRequest;
import krikbuzz_backend.dto.LeaderboardEntryResponse;
import krikbuzz_backend.dto.PredictionResponse;
import krikbuzz_backend.security.AuthenticatedUser;
import krikbuzz_backend.service.PredictionService;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/matches/{matchId}")
public class PredictionController {

    private final PredictionService predictionService;

    public PredictionController(PredictionService predictionService) {
        this.predictionService = predictionService;
    }

    @PostMapping("/predictions")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('FAN')")
    public PredictionResponse submitPrediction(
            @PathVariable String matchId,
            @Valid @RequestBody CreatePredictionRequest request,
            @AuthenticationPrincipal AuthenticatedUser actor) {
        return predictionService.submitPrediction(matchId, request, actor);
    }

    @GetMapping("/predictions/me")
    @PreAuthorize("hasRole('FAN')")
    public List<PredictionResponse> getMyPredictions(
            @PathVariable String matchId,
            @AuthenticationPrincipal AuthenticatedUser actor) {
        return predictionService.getMyPredictions(matchId, actor.id());
    }

    @GetMapping("/leaderboard")
    public List<LeaderboardEntryResponse> getLeaderboard(@PathVariable String matchId) {
        return predictionService.getLeaderboard(matchId);
    }
}
