package krikbuzz_backend.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record CreateBallRequest(

    @NotNull(message = "innings is required")
    @Min(value = 1, message = "innings must be at least 1")
    Integer innings,

    @NotNull(message = "overNumber is required")
    @Min(value = 0, message = "overNumber cannot be negative")
    Integer overNumber,

    @NotNull(message = "batterRuns is required")
    @Min(value = 0, message = "batterRuns cannot be negative")
    Integer batterRuns,

    @NotNull(message = "extraRuns is required")
    @Min(value = 0, message = "extraRuns cannot be negative")
    Integer extraRuns,

    @NotNull(message = "wicket is required")
    Boolean wicket,

    @NotNull(message = "legalDelivery is required")
    Boolean legalDelivery,

    String extraType,

    String commentary

) {}
