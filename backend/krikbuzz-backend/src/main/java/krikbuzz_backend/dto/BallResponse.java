package krikbuzz_backend.dto;



import java.time.LocalDateTime;

public record BallResponse(
    Long seq,
    Integer innings,
    Integer overNumber,
    Integer batterRuns,
    Integer extraRuns,
    Integer totalRuns,
    boolean wicket,
    boolean legalDelivery,
    String extraType,
    String commentary,
    LocalDateTime createdAt,
    Integer cycle
) {}
