package krikbuzz_backend.moderation;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;

/**
 * Primary ChatModerationService orchestrating Gemini -> Groq fallback.
 *
 * Guarantees:
 * - Always attempts the primary provider (Gemini) first.
 * - Invokes the secondary provider (Groq) ONLY when fallback is enabled, secondary is configured,
 *   and primary throws ModerationUnavailableException.
 * - Never calls secondary on a valid ALLOW or BLOCK decision from primary.
 * - Never allows secondary to override a primary BLOCK decision.
 * - Never retries either provider automatically.
 * - Fails closed (throws ModerationUnavailableException -> HTTP 503) if both providers are unavailable.
 */
@Service
@Primary
public class FallbackChatModerationService implements ChatModerationService {

    private static final Logger log = LoggerFactory.getLogger(FallbackChatModerationService.class);

    private final ModerationProvider primary;
    private final ModerationProvider secondary;
    private final boolean fallbackEnabled;

    public FallbackChatModerationService(
            @Qualifier("geminiModerationProvider") ModerationProvider primary,
            @Qualifier("groqModerationProvider") ModerationProvider secondary,
            @Value("${app.moderation.fallback-enabled:true}") boolean fallbackEnabled) {
        this.primary = primary;
        this.secondary = secondary;
        this.fallbackEnabled = fallbackEnabled;
        log.info("Chat moderation router initialized (primary={}, secondary={}, fallbackEnabled={}, primaryConfigured={}, secondaryConfigured={}).",
                primary.providerName(),
                secondary.providerName(),
                fallbackEnabled,
                primary.isConfigured(),
                secondary.isConfigured());
    }

    @Override
    public ModerationResult moderate(String text) {
        try {
            ModerationResult primaryResult = primary.moderate(text);
            log.info("Chat moderation decision: provider={} fallbackUsed=false decision={}",
                    primary.providerName(), primaryResult.decision());
            return primaryResult;
        } catch (ModerationUnavailableException primaryEx) {
            if (!fallbackEnabled) {
                log.warn("Chat moderation fallback skipped: primary={} fallback={} reason=disabled finalResult=503_unavailable",
                        primary.providerName(), secondary.providerName());
                throw primaryEx;
            }
            if (!secondary.isConfigured()) {
                log.warn("Chat moderation fallback skipped: primary={} fallback={} reason=not_configured finalResult=503_unavailable",
                        primary.providerName(), secondary.providerName());
                throw primaryEx;
            }

            log.warn("Chat moderation transition: primary={} status=unavailable fallback={} action=attempt",
                    primary.providerName(), secondary.providerName());
            try {
                ModerationResult fallbackResult = secondary.moderate(text);
                log.info("Chat moderation decision: provider={} fallbackUsed=true decision={}",
                        secondary.providerName(), fallbackResult.decision());
                return fallbackResult;
            } catch (ModerationUnavailableException secondaryEx) {
                log.warn("Chat moderation fallback failed: primary={} fallback={} status=unavailable finalResult=503_unavailable",
                        primary.providerName(), secondary.providerName());
                throw secondaryEx;
            }
        }
    }
}
