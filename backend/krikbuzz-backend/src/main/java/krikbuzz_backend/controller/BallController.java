package krikbuzz_backend.controller;

import jakarta.validation.Valid;
import krikbuzz_backend.dto.BallHistoryResponse;
import krikbuzz_backend.dto.BallResponse;
import krikbuzz_backend.dto.CreateBallRequest;
import krikbuzz_backend.service.BallService;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/matches/{matchId}/balls")
public class BallController {

    private final BallService ballService;

    public BallController(BallService ballService) {
        this.ballService = ballService;
    }

    // GET: Retrieve ball history
    @GetMapping
    public BallHistoryResponse getBalls(
            @PathVariable String matchId,
            @RequestParam(defaultValue = "0") Long since) {

        return ballService.getBallsAfter(matchId, since);
    }

    // POST: Create a new ball event
    @PostMapping
    public BallResponse createBall(
            @PathVariable String matchId,
            @Valid @RequestBody CreateBallRequest request) {

        return ballService.createBall(matchId, request);
    }
}