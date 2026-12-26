package krikbuzz_backend.controller;

import krikbuzz_backend.dto.BallResponse;
import krikbuzz_backend.dto.MatchCycleResultResponse;
import krikbuzz_backend.dto.MatchResponse;
import krikbuzz_backend.service.BallService;
import krikbuzz_backend.service.MatchService;
import krikbuzz_backend.simulator.DemoSimulatorService;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Locale;
import java.util.Map;

@RestController
@RequestMapping("/api/matches")
public class MatchController {

    private final MatchService matchService;
    private final BallService ballService;
    private final DemoSimulatorService simulatorService;

    public MatchController(
            MatchService matchService,
            BallService ballService,
            DemoSimulatorService simulatorService) {
        this.matchService = matchService;
        this.ballService = ballService;
        this.simulatorService = simulatorService;
    }

    @GetMapping
    public List<MatchResponse> getAllMatches() {
        return matchService.getAllMatches();
    }

    @GetMapping("/{matchId}/results")
    public List<MatchCycleResultResponse> getCycleResults(
            @PathVariable String matchId,
            @RequestParam(defaultValue = "20") int limit) {
        return ballService.getCycleResults(matchId, limit);
    }

    /**
     * Admin-only simulation control endpoint.
     * Supports actions: start, stop, status (default), step.
     */
    @PostMapping("/{matchId}/simulate")
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> controlSimulation(
            @PathVariable String matchId,
            @RequestBody(required = false) Map<String, Object> body) {
        matchService.requireMatchExists(matchId);

        String action = "status";
        if (body != null && body.get("action") != null) {
            action = String.valueOf(body.get("action")).trim().toLowerCase(Locale.ROOT);
        }

        BallResponse lastBall = null;
        switch (action) {
            case "start" -> {
                simulatorService.requireDemoMatch(matchId);
                simulatorService.start();
            }
            case "stop" -> {
                simulatorService.requireDemoMatch(matchId);
                simulatorService.stop();
            }
            case "step" -> {
                simulatorService.requireDemoMatch(matchId);
                lastBall = simulatorService.step();
            }
            case "status" -> {
                // Read-only status lookup
            }
            default -> throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Unsupported action: " + action + ". Allowed values: start, stop, status, step"
            );
        }

        return simulatorService.buildStatus(matchId, action, lastBall);
    }
}
