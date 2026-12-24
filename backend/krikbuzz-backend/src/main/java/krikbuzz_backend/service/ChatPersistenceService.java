package krikbuzz_backend.service;

import krikbuzz_backend.dto.ChatEventMessage;
import krikbuzz_backend.dto.ChatMessageResponse;
import krikbuzz_backend.entity.ChatMessage;
import krikbuzz_backend.realtime.ChatMessageCommittedEvent;
import krikbuzz_backend.repository.ChatMessageRepository;
import krikbuzz_backend.repository.MatchRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Handles short, isolated database transactions for chat persistence and history reads.
 * Separated from ChatService so external Gemini moderation calls never run inside a DB transaction.
 */
@Service
public class ChatPersistenceService {

    private final ChatMessageRepository chatMessageRepository;
    private final MatchRepository matchRepository;
    private final ApplicationEventPublisher eventPublisher;

    public ChatPersistenceService(
            ChatMessageRepository chatMessageRepository,
            MatchRepository matchRepository,
            ApplicationEventPublisher eventPublisher) {
        this.chatMessageRepository = chatMessageRepository;
        this.matchRepository = matchRepository;
        this.eventPublisher = eventPublisher;
    }

    @Transactional(readOnly = true)
    public void requireMatchExists(String matchId) {
        if (!matchRepository.existsById(matchId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Match not found");
        }
    }

    @Transactional(readOnly = true)
    public List<ChatMessageResponse> getRecentMessages(String matchId) {
        requireMatchExists(matchId);
        List<ChatMessage> newestFirst = new ArrayList<>(
                chatMessageRepository.findTop50ByMatchIdOrderByCreatedAtDescIdDesc(matchId)
        );
        // Reverse so callers receive the 50 most recent messages in chronological (oldest-first) order.
        Collections.reverse(newestFirst);
        return newestFirst.stream()
                .map(ChatMessageResponse::fromEntity)
                .toList();
    }

    @Transactional
    public ChatMessage saveApprovedMessage(String matchId, Long userId, String displayName, String text) {
        requireMatchExists(matchId);
        ChatMessage saved = chatMessageRepository.saveAndFlush(new ChatMessage(matchId, userId, displayName, text));
        eventPublisher.publishEvent(new ChatMessageCommittedEvent(ChatEventMessage.fromEntity(saved)));
        return saved;
    }
}
