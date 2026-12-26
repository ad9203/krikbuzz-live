package krikbuzz_backend.commentary;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Orchestrates Gemini primary -> Groq secondary commentary generation.
 * Zero automatic retries; throws CommentaryGenerationException only if no provider produces valid output.
 */
@Service
public class FallbackCommentaryService {

    private static final Logger log = LoggerFactory.getLogger(FallbackCommentaryService.class);

    private final CommentaryProvider primary;
    private final CommentaryProvider secondary;
    private final boolean fallbackEnabled;

    public FallbackCommentaryService(
            @Qualifier("geminiCommentaryProvider") CommentaryProvider primary,
            @Qualifier("groqCommentaryProvider") CommentaryProvider secondary,
            @Value("${app.commentary.fallback-enabled:true}") boolean fallbackEnabled) {
        this.primary = primary;
        this.secondary = secondary;
        this.fallbackEnabled = fallbackEnabled;
        log.info("Commentary router initialized (primary={}, secondary={}, fallbackEnabled={}, primaryConfigured={}, secondaryConfigured={}).",
                primary.providerName(),
                secondary.providerName(),
                fallbackEnabled,
                primary.isConfigured(),
                secondary.isConfigured());
    }

    public boolean hasConfiguredProvider() {
        return primary.isConfigured() || (fallbackEnabled && secondary.isConfigured());
    }

    public CommentaryResult generate(CommentaryContext context) {
        try {
            return primary.generate(context);
        } catch (CommentaryGenerationException primaryEx) {
            if (!fallbackEnabled) {
                log.warn("Commentary fallback skipped: primary={} fallback={} reason=disabled matchId={} seq={}",
                        primary.providerName(), secondary.providerName(), context.matchId(), context.seq());
                throw primaryEx;
            }
            if (!secondary.isConfigured()) {
                log.warn("Commentary fallback skipped: primary={} fallback={} reason=not_configured matchId={} seq={}",
                        primary.providerName(), secondary.providerName(), context.matchId(), context.seq());
                throw primaryEx;
            }
            log.warn("Commentary fallback triggered: primary={} fallback={} matchId={} seq={}",
                    primary.providerName(), secondary.providerName(), context.matchId(), context.seq());
            return secondary.generate(context);
        }
    }
}
