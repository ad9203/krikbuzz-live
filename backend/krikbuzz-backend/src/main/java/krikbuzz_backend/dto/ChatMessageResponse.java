package krikbuzz_backend.dto;

import krikbuzz_backend.entity.ChatMessage;

import java.time.LocalDateTime;

/**
 * Public chat message representation.
 * Intentionally excludes internal userId and account credentials/emails.
 */
public record ChatMessageResponse(
        Long id,
        String matchId,
        String displayName,
        String text,
        LocalDateTime createdAt
) {
    public static ChatMessageResponse fromEntity(ChatMessage entity) {
        return new ChatMessageResponse(
                entity.getId(),
                entity.getMatchId(),
                entity.getDisplayName(),
                entity.getText(),
                entity.getCreatedAt()
        );
    }
}
