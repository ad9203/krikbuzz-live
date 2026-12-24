package krikbuzz_backend.controller;

import krikbuzz_backend.dto.MatchResponse;
import krikbuzz_backend.service.MatchService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/matches")
public class MatchController {

    private final MatchService matchService;

    public MatchController(MatchService matchService) {
        this.matchService = matchService;
    }

    @GetMapping
    public List<MatchResponse> getAllMatches() {
        return matchService.getAllMatches();
    }

    /**
     * Admin-only simulation control endpoint.
     * Continuous demo simulation loop is introduced in Phase 3.
     */
    @PostMapping("/{matchId}/simulate")
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> controlSimulation(
            @PathVariable String matchId,
            @RequestBody(required = false) Map<String, Object> body) {
        matchService.requireMatchExists(matchId);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("matchId", matchId);
        response.put("status", "not_started");
        response.put("message", "Admin access verified. Continuous simulator will be enabled in Phase 3.");
        return response;
    }
}
