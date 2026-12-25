package krikbuzz_backend.dto;

public record CycleStartedEventMessage(
        String type,
        String matchId,
        Integer cycle,
        Integer previousCycle
) {
    public static CycleStartedEventMessage of(String matchId, int cycle, int previousCycle) {
        return new CycleStartedEventMessage("cycle_started", matchId, cycle, previousCycle);
    }
}
