package krikbuzz_backend.realtime;

import krikbuzz_backend.dto.CommentaryEventMessage;

public record CommentaryCommittedEvent(CommentaryEventMessage message) {}
