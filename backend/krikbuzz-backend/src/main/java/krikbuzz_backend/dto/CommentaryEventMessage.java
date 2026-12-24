package krikbuzz_backend.dto;

import krikbuzz_backend.entity.BallCommentary;

import java.time.LocalDateTime;

/**
 * WebSocket event broadcast independently after AI commentary commits.
 * Does not alter type="ball" payload, seq tracking, or replay state.
 */
public record CommentaryEventMessage(
        String type,
        String matchId,
        Long seq,
        Integer cycle,
        Integer innings,
        Integer overNumber,
        String commentary,
        String source,
        LocalDateTime generatedAt
) {
    public static CommentaryEventMessage fromEntity(BallCommentary entity) {
        return new CommentaryEventMessage(
                "commentary",
                entity.getMatchId(),
                entity.getSeq(),
                entity.getCycle(),
                entity.getInnings(),
                entity.getOverNumber(),
                entity.getCommentary(),
                "ai",
                entity.getUpdatedAt()
        );
    }
}
