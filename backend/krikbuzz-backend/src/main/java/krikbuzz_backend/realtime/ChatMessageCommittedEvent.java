package krikbuzz_backend.realtime;

import krikbuzz_backend.dto.ChatEventMessage;

public record ChatMessageCommittedEvent(ChatEventMessage message) {}
