package krikbuzz_backend.service;

import krikbuzz_backend.ask.AskAnswerSanitizer;
import krikbuzz_backend.ask.AskUnavailableException;
import krikbuzz_backend.ask.FallbackAskService;
import krikbuzz_backend.ask.MatchContextSnapshot;
import krikbuzz_backend.ask.MatchFactsService;
import krikbuzz_backend.dto.AskMatchRequest;
import krikbuzz_backend.dto.AskMatchResponse;
import krikbuzz_backend.entity.Role;
import krikbuzz_backend.security.AuthenticatedUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Orchestrates Ask the Match WITHOUT holding a database transaction open during AI provider calls:
 * auth -> enabled check (503) -> match facts read-only TX (404) -> rate limit (429) -> AI call (200/503).
 * Does not persist questions or answers.
 */
@Service
public class AskMatchService {

    private static final Logger log = LoggerFactory.getLogger(AskMatchService.class);

    private final MatchFactsService matchFactsService;
    private final AskRateLimiter rateLimiter;
    private final FallbackAskService fallbackAskService;
    private final boolean enabled;

    public AskMatchService(
            MatchFactsService matchFactsService,
            AskRateLimiter rateLimiter,
            FallbackAskService fallbackAskService,
            @Value("${app.ask.enabled:false}") boolean enabled) {
        this.matchFactsService = matchFactsService;
        this.rateLimiter = rateLimiter;
        this.fallbackAskService = fallbackAskService;
        this.enabled = enabled;
        log.info("Ask the Match service initialized (enabled={}, hasConfiguredProvider={}).",
                this.enabled, fallbackAskService.hasConfiguredProvider());
    }

    // Intentionally NOT @Transactional so external Gemini/Groq calls never hold a DB connection.
    public AskMatchResponse ask(String matchId, AskMatchRequest request, AuthenticatedUser actor) {
        if (actor == null || actor.id() == null) {
            log.info("Ask request: auth=anonymous httpResult=401_unauthorized");
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        if (actor.role() != Role.FAN) {
            log.info("Ask request: auth=authenticated_non_fan httpResult=403_forbidden");
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only FAN users can ask match questions");
        }
        if (!enabled) {
            log.info("Ask request: auth=authenticated_fan feature=disabled httpResult=503_unavailable");
            throw new AskUnavailableException("Ask the Match is currently disabled");
        }

        // 1. Short read-only transaction to load and compute current-cycle match facts
        MatchContextSnapshot snapshot;
        try {
            snapshot = matchFactsService.buildSnapshot(matchId);
        } catch (ResponseStatusException ex) {
            if (ex.getStatusCode() == HttpStatus.NOT_FOUND) {
                log.info("Ask request: auth=authenticated_fan httpResult=404_not_found");
            }
            throw ex;
        }

        // 2. Enforce rolling 5/60s rate limit BEFORE invoking any AI provider
        AskRateLimiter.AcquireResult limit = rateLimiter.acquire(actor.id());
        if (!limit.allowed()) {
            log.info("Ask request: auth=authenticated_fan rateLimit=REJECTED windowCount={} maxQuestions={} httpResult=429_rate_limited",
                    limit.windowCount(), limit.maxQuestions());
            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "Rate limit exceeded: maximum 5 questions per 60 seconds"
            );
        }

        if (!fallbackAskService.hasConfiguredProvider()) {
            log.warn("Ask request: auth=authenticated_fan rateLimit=ALLOWED windowCount={} reason=no_provider_configured httpResult=503_unavailable",
                    limit.windowCount());
            throw new AskUnavailableException("Ask the Match AI service is currently unavailable");
        }

        String sanitizedQuestion = AskAnswerSanitizer.stripControlChars(request.question());
        log.info("Ask request: auth=authenticated_fan rateLimit=ALLOWED windowCount={} maxQuestions={} ai=started",
                limit.windowCount(), limit.maxQuestions());

        long startNanos = System.nanoTime();
        try {
            String answer = fallbackAskService.answer(snapshot, sanitizedQuestion);
            long durationMs = (System.nanoTime() - startNanos) / 1_000_000L;
            log.info("Ask request: auth=authenticated_fan rateLimit=ALLOWED windowCount={} durationMs={} httpResult=200_ok",
                    limit.windowCount(), durationMs);
            return new AskMatchResponse(answer);
        } catch (AskUnavailableException ex) {
            long durationMs = (System.nanoTime() - startNanos) / 1_000_000L;
            log.warn("Ask request: auth=authenticated_fan rateLimit=ALLOWED windowCount={} durationMs={} httpResult=503_unavailable",
                    limit.windowCount(), durationMs);
            throw ex;
        }
    }
}
