package krikbuzz_backend.ask;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Orchestrates Gemini primary -> Groq secondary Ask the Match fallback.
 * Zero automatic retries; throws AskUnavailableException (-> HTTP 503) if no provider succeeds.
 */
@Service
public class FallbackAskService {

    private static final Logger log = LoggerFactory.getLogger(FallbackAskService.class);

    private final AskAnswerProvider primary;
    private final AskAnswerProvider secondary;
    private final boolean fallbackEnabled;

    public FallbackAskService(
            @Qualifier("geminiAskProvider") AskAnswerProvider primary,
            @Qualifier("groqAskProvider") AskAnswerProvider secondary,
            @Value("${app.ask.fallback-enabled:true}") boolean fallbackEnabled) {
        this.primary = primary;
        this.secondary = secondary;
        this.fallbackEnabled = fallbackEnabled;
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

    public String answer(MatchContextSnapshot snapshot, String sanitizedQuestion) {
        try {
            String primaryAnswer = primary.answer(snapshot, sanitizedQuestion);
            log.info("Ask final decision: provider={} fallbackUsed=false matchId={}",
                    primary.providerName(), snapshot.matchId());
            return primaryAnswer;
        } catch (AskUnavailableException primaryEx) {
            if (!fallbackEnabled) {
                log.warn("Ask fallback skipped: primary={} fallback={} reason=disabled finalResult=503_unavailable",
                        primary.providerName(), secondary.providerName());
                throw primaryEx;
            }
            if (!secondary.isConfigured()) {
                log.warn("Ask fallback skipped: primary={} fallback={} reason=not_configured finalResult=503_unavailable",
                        primary.providerName(), secondary.providerName());
                throw primaryEx;
            }
            log.warn("Ask fallback triggered: primary={} fallback={} action=attempt matchId={}",
                    primary.providerName(), secondary.providerName(), snapshot.matchId());
            try {
                String fallbackAnswer = secondary.answer(snapshot, sanitizedQuestion);
                log.info("Ask final decision: provider={} fallbackUsed=true matchId={}",
                        secondary.providerName(), snapshot.matchId());
                return fallbackAnswer;
            } catch (AskUnavailableException secondaryEx) {
                log.warn("Ask fallback failed: primary={} fallback={} finalResult=503_unavailable",
                        primary.providerName(), secondary.providerName());
                throw secondaryEx;
            }
        }
    }
}
