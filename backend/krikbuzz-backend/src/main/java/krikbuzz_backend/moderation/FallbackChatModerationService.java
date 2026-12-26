package krikbuzz_backend.moderation;

import krikbuzz_backend.ai.ProviderCircuitBreaker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;

/**
 * Primary ChatModerationService orchestrating Gemini -> Groq fallback with independent circuit breakers.
 *
 * Guarantees:
 * - Always attempts the primary provider (Gemini) first when its circuit permits.
 * - When primary circuit is OPEN, skips primary and tries secondary (Groq) immediately.
 * - Invokes secondary ONLY when fallback is enabled, secondary is configured, secondary circuit permits,
 *   and primary is skipped or throws ModerationUnavailableException.
 * - Never calls secondary on a valid ALLOW or BLOCK decision from primary.
 * - Never allows secondary to override a primary BLOCK decision.
 * - Never retries either provider automatically.
 * - Fails closed (throws ModerationUnavailableException -> HTTP 503) if both providers are unavailable or OPEN.
 */
@Service
@Primary
public class FallbackChatModerationService implements ChatModerationService {

    private static final Logger log = LoggerFactory.getLogger(FallbackChatModerationService.class);
    private static final String OPERATION = "chat_moderation";

    private final ModerationProvider primary;
    private final ModerationProvider secondary;
    private final boolean fallbackEnabled;
    private final ProviderCircuitBreaker primaryBreaker;
    private final ProviderCircuitBreaker secondaryBreaker;

    @Autowired
    public FallbackChatModerationService(
            @Qualifier("geminiModerationProvider") ModerationProvider primary,
            @Qualifier("groqModerationProvider") ModerationProvider secondary,
            @Value("${app.moderation.fallback-enabled:true}") boolean fallbackEnabled,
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

    public FallbackChatModerationService(
            ModerationProvider primary,
            ModerationProvider secondary,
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

    public FallbackChatModerationService(
            ModerationProvider primary,
            ModerationProvider secondary,
            boolean fallbackEnabled,
            ProviderCircuitBreaker primaryBreaker,
            ProviderCircuitBreaker secondaryBreaker) {
        this.primary = primary;
        this.secondary = secondary;
        this.fallbackEnabled = fallbackEnabled;
        this.primaryBreaker = primaryBreaker;
        this.secondaryBreaker = secondaryBreaker;
        log.info("Chat moderation router initialized (primary={}, secondary={}, fallbackEnabled={}, primaryConfigured={}, secondaryConfigured={}).",
                primary.providerName(),
                secondary.providerName(),
                fallbackEnabled,
                primary.isConfigured(),
                secondary.isConfigured());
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

    @Override
    public ModerationResult moderate(String text) {
        ModerationUnavailableException primaryFailure = null;

        if (primaryBreaker.allowRequest()) {
            long t0 = System.nanoTime();
            try {
                ModerationResult primaryResult = primary.moderate(text);
                long durationMs = elapsedMs(t0);
                // Valid ALLOW or BLOCK proves provider health (never count BLOCK as a failure).
                primaryBreaker.recordSuccess();
                log.info("Chat moderation decision: operation={} provider={} fallbackUsed=false circuit={} durationMs={} decision={}",
                        OPERATION, primary.providerName(), primaryBreaker.getState(), durationMs, primaryResult.decision());
                return primaryResult;
            } catch (ModerationUnavailableException primaryEx) {
                long durationMs = elapsedMs(t0);
                primaryBreaker.recordFailure("unavailable");
                log.warn("Chat moderation primary failed: operation={} provider={} circuit={} durationMs={} category=unavailable",
                        OPERATION, primary.providerName(), primaryBreaker.getState(), durationMs);
                primaryFailure = primaryEx;
            }
        } else {
            log.warn("Chat moderation primary skipped: operation={} provider={} circuit={} reason=circuit_open",
                    OPERATION, primary.providerName(), primaryBreaker.getState());
            primaryFailure = new ModerationUnavailableException("Chat moderation service is unavailable");
        }

        if (!fallbackEnabled) {
            log.warn("Chat moderation fallback skipped: operation={} primary={} fallback={} reason=disabled finalResult=503_unavailable",
                    OPERATION, primary.providerName(), secondary.providerName());
            throw primaryFailure;
        }
        if (!secondary.isConfigured()) {
            log.warn("Chat moderation fallback skipped: operation={} primary={} fallback={} reason=not_configured finalResult=503_unavailable",
                    OPERATION, primary.providerName(), secondary.providerName());
            throw primaryFailure;
        }
        if (!secondaryBreaker.allowRequest()) {
            log.warn("Chat moderation fallback skipped: operation={} primary={} fallback={} circuit={} reason=circuit_open finalResult=503_unavailable",
                    OPERATION, primary.providerName(), secondary.providerName(), secondaryBreaker.getState());
            throw primaryFailure;
        }

        log.warn("Chat moderation transition: operation={} primary={} status=unavailable fallback={} action=attempt",
                OPERATION, primary.providerName(), secondary.providerName());
        long t0 = System.nanoTime();
        try {
            ModerationResult fallbackResult = secondary.moderate(text);
            long durationMs = elapsedMs(t0);
            secondaryBreaker.recordSuccess();
            log.info("Chat moderation decision: operation={} provider={} fallbackUsed=true circuit={} durationMs={} decision={}",
                    OPERATION, secondary.providerName(), secondaryBreaker.getState(), durationMs, fallbackResult.decision());
            return fallbackResult;
        } catch (ModerationUnavailableException secondaryEx) {
            long durationMs = elapsedMs(t0);
            secondaryBreaker.recordFailure("unavailable");
            log.warn("Chat moderation fallback failed: operation={} primary={} fallback={} circuit={} durationMs={} finalResult=503_unavailable",
                    OPERATION, primary.providerName(), secondary.providerName(), secondaryBreaker.getState(), durationMs);
            throw secondaryEx;
        }
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }
}
