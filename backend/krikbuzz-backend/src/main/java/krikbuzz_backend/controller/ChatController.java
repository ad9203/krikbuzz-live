package krikbuzz_backend.controller;

import jakarta.validation.Valid;
import krikbuzz_backend.dto.ChatMessageRequest;
import krikbuzz_backend.dto.ChatMessageResponse;
import krikbuzz_backend.security.AuthenticatedUser;
import krikbuzz_backend.service.ChatService;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/matches/{matchId}/chat")
public class ChatController {

    private final ChatService chatService;

    public ChatController(ChatService chatService) {
        this.chatService = chatService;
    }

    @GetMapping
    public List<ChatMessageResponse> getRecentChat(@PathVariable String matchId) {
        return chatService.getRecentMessages(matchId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('FAN')")
    public ChatMessageResponse postChatMessage(
            @PathVariable String matchId,
            @Valid @RequestBody ChatMessageRequest request,
            @AuthenticationPrincipal AuthenticatedUser actor) {
        return chatService.postMessage(matchId, request, actor);
    }
}
