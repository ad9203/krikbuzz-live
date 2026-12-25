package krikbuzz_backend.controller;

import jakarta.validation.Valid;
import krikbuzz_backend.dto.AskMatchRequest;
import krikbuzz_backend.dto.AskMatchResponse;
import krikbuzz_backend.security.AuthenticatedUser;
import krikbuzz_backend.service.AskMatchService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/matches/{matchId}/ask")
public class AskMatchController {

    private final AskMatchService askMatchService;

    public AskMatchController(AskMatchService askMatchService) {
        this.askMatchService = askMatchService;
    }

    @PostMapping
    @PreAuthorize("hasRole('FAN')")
    public AskMatchResponse askMatch(
            @PathVariable String matchId,
            @Valid @RequestBody AskMatchRequest request,
            @AuthenticationPrincipal AuthenticatedUser actor) {
        return askMatchService.ask(matchId, request, actor);
    }
}
