package krikbuzz_backend.moderation;

/**
 * Named moderation provider contract extending the stable ChatModerationService interface.
 * Allows fallback orchestration without changing ChatService.
 */
public interface ModerationProvider extends ChatModerationService {

    String providerName();

    boolean isConfigured();
}
