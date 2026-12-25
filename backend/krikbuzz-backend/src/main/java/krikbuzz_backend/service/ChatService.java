package krikbuzz_backend.service;

import krikbuzz_backend.dto.ChatMessageRequest;
import krikbuzz_backend.dto.ChatMessageResponse;
import krikbuzz_backend.entity.ChatMessage;
import krikbuzz_backend.entity.Role;
import krikbuzz_backend.moderation.ChatModerationService;
import krikbuzz_backend.moderation.ModerationResult;
import krikbuzz_backend.moderation.ModerationUnavailableException;
import krikbuzz_backend.security.AuthenticatedUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.net.http.HttpTimeoutException;
import java.util.List;
import java.util.Locale;

/**
 * Orchestrates fan chat WITHOUT holding a database transaction open during Gemini moderation:
 * authenticate -> validate -> match check -> rate limit (429) -> moderate (422/503) -> short TX save + AFTER_COMMIT broadcast.
 */
@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    private final ChatPersistenceService persistenceService;
    private final ChatRateLimiter rateLimiter;
    private final ChatModerationService moderationService;

    public ChatService(
            ChatPersistenceService persistenceService,
            ChatRateLimiter rateLimiter,
            ChatModerationService moderationService) {
        this.persistenceService = persistenceService;
        this.rateLimiter = rateLimiter;
        this.moderationService = moderationService;
    }

    public List<ChatMessageResponse> getRecentMessages(String matchId) {
        return persistenceService.getRecentMessages(matchId);
    }

    // Intentionally NOT @Transactional so the external Gemini HTTP call never holds a DB connection.
    public ChatMessageResponse postMessage(
            String matchId,
            ChatMessageRequest request,
            AuthenticatedUser actor) {
        if (actor == null || actor.id() == null) {
            log.info("Chat request: auth=anonymous httpResult=401_unauthorized");
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        if (actor.role() != Role.FAN) {
            log.info("Chat request: auth=authenticated_non_fan httpResult=403_forbidden");
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only FAN users can post chat messages");
        }

        // 1. Short read-only check that the target match exists and its current cycle is open
        int activeCycle;
        try {
            activeCycle = persistenceService.requireActiveCycleForChat(matchId);
        } catch (ResponseStatusException ex) {
            if (ex.getStatusCode() == HttpStatus.NOT_FOUND) {
                log.info("Chat request: auth=authenticated_fan httpResult=404_not_found");
            } else if (ex.getStatusCode() == HttpStatus.CONFLICT) {
                log.info("Chat request: auth=authenticated_fan httpResult=409_cycle_completed");
            }
            throw ex;
        }

        // 2. Enforce rolling rate limit BEFORE calling Gemini to preserve quota
        ChatRateLimiter.AcquireResult limit = rateLimiter.acquire(actor.id());
        if (!limit.allowed()) {
            log.info("Chat request: auth=authenticated_fan rateLimit=REJECTED windowCount={} maxMessages={} httpResult=429_rate_limited",
                    limit.windowCount(), limit.maxMessages());
            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "Rate limit exceeded: maximum 5 messages per 10 seconds"
            );
        }

        log.info("Chat request: auth=authenticated_fan rateLimit=ALLOWED windowCount={} maxMessages={} moderation=started",
                limit.windowCount(), limit.maxMessages());

        // 3. Moderate outside any DB transaction (422 if abusive, 503 if unavailable/timeout/quota)
        long startNanos = System.nanoTime();
        ModerationResult result;
        try {
            result = moderationService.moderate(request.text());
        } catch (ModerationUnavailableException ex) {
            long durationMs = (System.nanoTime() - startNanos) / 1_000_000L;
            String moderationEvent = isTimeout(ex) ? "timed_out" : "failed";
            log.warn("Chat request: auth=authenticated_fan rateLimit=ALLOWED windowCount={} maxMessages={} moderation={} durationMs={} httpResult=503_moderation_unavailable",
                    limit.windowCount(), limit.maxMessages(), moderationEvent, durationMs);
            throw ex;
        }

        long durationMs = (System.nanoTime() - startNanos) / 1_000_000L;
        if (result.isBlocked()) {
            log.info("Chat request: auth=authenticated_fan rateLimit=ALLOWED windowCount={} maxMessages={} moderation=completed decision=BLOCK durationMs={} httpResult=422_blocked",
                    limit.windowCount(), limit.maxMessages(), durationMs);
            throw new ResponseStatusException(
                    HttpStatus.UNPROCESSABLE_CONTENT,
                    result.reason() != null ? result.reason() : "Message rejected by moderation"
            );
        }

        // 4. Short transaction to persist approved message and publish AFTER_COMMIT WebSocket event
        ChatMessage saved = persistenceService.saveApprovedMessage(
                matchId,
                activeCycle,
                actor.id(),
                actor.name(),
                request.text()
        );
        log.info("Chat request: auth=authenticated_fan rateLimit=ALLOWED windowCount={} maxMessages={} moderation=completed decision=ALLOW durationMs={} httpResult=201_created",
                limit.windowCount(), limit.maxMessages(), durationMs);
        return ChatMessageResponse.fromEntity(saved);
    }

    private static boolean isTimeout(ModerationUnavailableException ex) {
        Throwable cause = ex.getCause();
        if (cause instanceof HttpTimeoutException || cause instanceof InterruptedException) {
            return true;
        }
        String message = ex.getMessage();
        return message != null && message.toLowerCase(Locale.ROOT).contains("timed out");
    }
}
