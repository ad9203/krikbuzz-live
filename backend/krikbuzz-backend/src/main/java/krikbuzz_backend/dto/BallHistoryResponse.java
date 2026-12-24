package krikbuzz_backend.dto;



import java.util.List;

public record BallHistoryResponse(
    List<BallResponse> balls
) {}
