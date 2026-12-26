package krikbuzz_backend.ask;

import krikbuzz_backend.ai.ProviderCircuitBreaker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;

/**
 * Orchestrates Gemini primary -> Groq secondary Ask the Match fallback with independent circuit breakers.
 * Zero automatic retries; throws AskUnavailableException (-> HTTP 503) if no provider succeeds.
 */
@Service
public class FallbackAskService {

    private static final Logger log = LoggerFactory.getLogger(FallbackAskService.class);
    private static final String OPERATION = "ask";

    private final AskAnswerProvider primary;
    private final AskAnswerProvider secondary;
    private final boolean fallbackEnabled;
    private final ProviderCircuitBreaker primaryBreaker;
    private final ProviderCircuitBreaker secondaryBreaker;

    @Autowired
    public FallbackAskService(
            @Qualifier("geminiAskProvider") AskAnswerProvider primary,
            @Qualifier("groqAskProvider") AskAnswerProvider secondary,
            @Value("${app.ask.fallback-enabled:true}") boolean fallbackEnabled,
            @Value("${app.ai.circuit-breaker.failure-threshold:2}") int failureThreshold,
            @Value("${app.ai.circuit-breaker.cooldown-seconds:30}") long cooldownSeconds) {
        this(
                primary,
                secondary,
                fallbackEnabled,
                new ProviderCircuitBreaker(safeProviderName(primary.providerName(), "gemini"), OPERATION, failureThreshold, Duration.ofSeconds(Math.max(1L, cooldownSeconds)), Clock.systemUTC()),
                new ProviderCircuitBreaker(safeProviderName(secondary.providerName(), "groq"), OPERATION, failureThreshold, Duration.ofSeconds(Math.max(1L, cooldownSeconds)), Clock.systemUTC())
        );
    }

    public FallbackAskService(
            AskAnswerProvider primary,
            AskAnswerProvider secondary,
            boolean fallbackEnabled) {
        this(
                primary,
                secondary,
                fallbackEnabled,
                new ProviderCircuitBreaker(safeProviderName(primary.providerName(), "gemini"), OPERATION, 2, Duration.ofSeconds(30), Clock.systemUTC()),
                new ProviderCircuitBreaker(safeProviderName(secondary.providerName(), "groq"), OPERATION, 2, Duration.ofSeconds(30), Clock.systemUTC())
        );
    }

    private static String safeProviderName(String name, String fallback) {
        return (name == null || name.isBlank()) ? fallback : name;
    }

    public FallbackAskService(
            AskAnswerProvider primary,
            AskAnswerProvider secondary,
            boolean fallbackEnabled,
            ProviderCircuitBreaker primaryBreaker,
            ProviderCircuitBreaker secondaryBreaker) {
        this.primary = primary;
        this.secondary = secondary;
        this.fallbackEnabled = fallbackEnabled;
        this.primaryBreaker = primaryBreaker;
        this.secondaryBreaker = secondaryBreaker;
        log.info("Ask router initialized (primary={}, secondary={}, fallbackEnabled={}, primaryConfigured={}, secondaryConfigured={}).",
                primary.providerName(),
                secondary.providerName(),
                fallbackEnabled,
                primary.isConfigured(),
                secondary.isConfigured());
    }

    public boolean hasConfiguredProvider() {
        return primary.isConfigured() || (fallbackEnabled && secondary.isConfigured());
    }

    public void resetBreakers() {
        primaryBreaker.reset();
        secondaryBreaker.reset();
    }

    ProviderCircuitBreaker getPrimaryBreaker() {
        return primaryBreaker;
    }

    ProviderCircuitBreaker getSecondaryBreaker() {
        return secondaryBreaker;
    }

    public String answer(MatchContextSnapshot snapshot, String sanitizedQuestion) {
        AskUnavailableException primaryFailure = null;

        if (primaryBreaker.allowRequest()) {
            long t0 = System.nanoTime();
            try {
                String primaryAnswer = primary.answer(snapshot, sanitizedQuestion);
                long durationMs = elapsedMs(t0);
                primaryBreaker.recordSuccess();
                log.info("Ask final decision: operation={} provider={} fallbackUsed=false circuit={} durationMs={} matchId={}",
                        OPERATION, primary.providerName(), primaryBreaker.getState(), durationMs, snapshot.matchId());
                return primaryAnswer;
            } catch (AskUnavailableException primaryEx) {
                long durationMs = elapsedMs(t0);
                primaryBreaker.recordFailure("unavailable");
                log.warn("Ask primary failed: operation={} provider={} circuit={} durationMs={} category=unavailable matchId={}",
                        OPERATION, primary.providerName(), primaryBreaker.getState(), durationMs, snapshot.matchId());
                primaryFailure = primaryEx;
            }
        } else {
            log.warn("Ask primary skipped: operation={} provider={} circuit={} reason=circuit_open matchId={}",
                    OPERATION, primary.providerName(), primaryBreaker.getState(), snapshot.matchId());
            primaryFailure = new AskUnavailableException("Ask service is unavailable");
        }

        if (!fallbackEnabled) {
            log.warn("Ask fallback skipped: operation={} primary={} fallback={} reason=disabled finalResult=503_unavailable",
                    OPERATION, primary.providerName(), secondary.providerName());
            throw primaryFailure;
        }
        if (!secondary.isConfigured()) {
            log.warn("Ask fallback skipped: operation={} primary={} fallback={} reason=not_configured finalResult=503_unavailable",
                    OPERATION, primary.providerName(), secondary.providerName());
            throw primaryFailure;
        }
        if (!secondaryBreaker.allowRequest()) {
            log.warn("Ask fallback skipped: operation={} primary={} fallback={} circuit={} reason=circuit_open finalResult=503_unavailable",
                    OPERATION, primary.providerName(), secondary.providerName(), secondaryBreaker.getState());
            throw primaryFailure;
        }

        log.warn("Ask fallback triggered: operation={} primary={} fallback={} action=attempt matchId={}",
                OPERATION, primary.providerName(), secondary.providerName(), snapshot.matchId());
        long t0 = System.nanoTime();
        try {
            String fallbackAnswer = secondary.answer(snapshot, sanitizedQuestion);
            long durationMs = elapsedMs(t0);
            secondaryBreaker.recordSuccess();
            log.info("Ask final decision: operation={} provider={} fallbackUsed=true circuit={} durationMs={} matchId={}",
                    OPERATION, secondary.providerName(), secondaryBreaker.getState(), durationMs, snapshot.matchId());
            return fallbackAnswer;
        } catch (AskUnavailableException secondaryEx) {
            long durationMs = elapsedMs(t0);
            secondaryBreaker.recordFailure("unavailable");
            log.warn("Ask fallback failed: operation={} primary={} fallback={} circuit={} durationMs={} finalResult=503_unavailable",
                    OPERATION, primary.providerName(), secondary.providerName(), secondaryBreaker.getState(), durationMs);
            throw secondaryEx;
        }
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }
}
