package krikbuzz_backend.service;

import krikbuzz_backend.config.PersistedTimestampConfig;
import krikbuzz_backend.dto.ChatEventMessage;
import krikbuzz_backend.dto.ChatMessageResponse;
import krikbuzz_backend.entity.ChatMessage;
import krikbuzz_backend.entity.Match;
import krikbuzz_backend.realtime.ChatMessageCommittedEvent;
import krikbuzz_backend.repository.ChatMessageRepository;
import krikbuzz_backend.repository.MatchCycleResultRepository;
import krikbuzz_backend.repository.MatchRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.LocalDateTime;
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
    private final MatchCycleResultRepository matchCycleResultRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock persistedTimestampClock;

    public ChatPersistenceService(
            ChatMessageRepository chatMessageRepository,
            MatchRepository matchRepository,
            MatchCycleResultRepository matchCycleResultRepository,
            ApplicationEventPublisher eventPublisher,
            @Qualifier(PersistedTimestampConfig.BEAN_NAME) Clock persistedTimestampClock) {
        this.chatMessageRepository = chatMessageRepository;
        this.matchRepository = matchRepository;
        this.matchCycleResultRepository = matchCycleResultRepository;
        this.eventPublisher = eventPublisher;
        this.persistedTimestampClock = persistedTimestampClock;
    }

    @Transactional(readOnly = true)
    public void requireMatchExists(String matchId) {
        if (!matchRepository.existsById(matchId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Match not found");
        }
    }

    /**
     * Validates the match exists and returns its active cycle if that cycle is still open.
     * Rejects chat submissions targeting a completed cycle with HTTP 409.
     */
    @Transactional(readOnly = true)
    public int requireActiveCycleForChat(String matchId) {
        Match match = matchRepository.findById(matchId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Match not found"));
        int currentCycle = match.getCurrentCycle();
        if (matchCycleResultRepository.existsByMatchIdAndCycle(matchId, currentCycle)) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "This match cycle has ended. Please wait for the next cycle to chat."
            );
        }
        return currentCycle;
    }

    @Transactional(readOnly = true)
    public List<ChatMessageResponse> getRecentMessages(String matchId) {
        Match match = matchRepository.findById(matchId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Match not found"));
        int currentCycle = match.getCurrentCycle();
        List<ChatMessage> newestFirst = new ArrayList<>(
                chatMessageRepository.findTop50ByMatchIdAndCycleOrderByCreatedAtDescIdDesc(matchId, currentCycle)
        );
        // Reverse so callers receive the 50 most recent messages in chronological (oldest-first) order.
        Collections.reverse(newestFirst);
        return newestFirst.stream()
                .map(ChatMessageResponse::fromEntity)
                .toList();
    }

    @Transactional
    public ChatMessage saveApprovedMessage(
            String matchId,
            int expectedCycle,
            Long userId,
            String displayName,
            String text) {
        // Short pessimistic lock only for persistence (never held during external AI moderation).
        Match match = matchRepository.findByIdForUpdate(matchId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Match not found"));
        int currentCycle = match.getCurrentCycle();
        if (currentCycle != expectedCycle || matchCycleResultRepository.existsByMatchIdAndCycle(matchId, currentCycle)) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "This match cycle has ended. Please post in the new cycle."
            );
        }
        ChatMessage message = new ChatMessage(matchId, currentCycle, userId, displayName, text);
        message.setCreatedAt(LocalDateTime.now(persistedTimestampClock));
        ChatMessage saved = chatMessageRepository.saveAndFlush(message);
        eventPublisher.publishEvent(new ChatMessageCommittedEvent(ChatEventMessage.fromEntity(saved)));
        return saved;
    }
}
