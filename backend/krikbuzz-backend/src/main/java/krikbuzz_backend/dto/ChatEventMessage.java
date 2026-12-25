package krikbuzz_backend.dto;

import krikbuzz_backend.entity.ChatMessage;

import java.time.LocalDateTime;

/**
 * WebSocket event broadcast for approved chat messages.
 * Separate from type="ball" and intentionally omits internal userId.
 */
public record ChatEventMessage(
        String type,
        Long id,
        String matchId,
        Integer cycle,
        String displayName,
        String text,
        LocalDateTime createdAt
) {
    public static ChatEventMessage fromEntity(ChatMessage entity) {
        return new ChatEventMessage(
                "chat",
                entity.getId(),
                entity.getMatchId(),
                entity.getCycle(),
                entity.getDisplayName(),
                entity.getText(),
                entity.getCreatedAt()
        );
    }
}
