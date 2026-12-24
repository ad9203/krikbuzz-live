package krikbuzz_backend.moderation;

public interface ChatModerationService {
    ModerationResult moderate(String text);
}
