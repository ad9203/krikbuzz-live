package krikbuzz_backend.realtime;

import krikbuzz_backend.dto.PredictionUpdateMessage;

public record PredictionSettledEvent(PredictionUpdateMessage message) {}
