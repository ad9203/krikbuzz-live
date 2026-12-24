package krikbuzz_backend.moderation;

public record ModerationResult(
        ModerationDecision decision,
        String reason
) {
    public static ModerationResult allow() {
        return new ModerationResult(ModerationDecision.ALLOW, null);
    }

    public static ModerationResult block(String reason) {
        String safeReason = (reason == null || reason.isBlank())
                ? "Message violates community guidelines."
                : reason.trim();
        return new ModerationResult(ModerationDecision.BLOCK, safeReason);
    }

    public boolean isBlocked() {
        return decision != ModerationDecision.ALLOW;
    }
}
