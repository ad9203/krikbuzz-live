package krikbuzz_backend.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record CreatePredictionRequest(
        @NotNull(message = "innings is required")
        @Min(value = 1, message = "innings must be 1 or 2")
        @Max(value = 2, message = "innings must be 1 or 2")
        Integer innings,

        @NotNull(message = "over is required")
        @Min(value = 0, message = "over cannot be negative")
        Integer over,

        @NotBlank(message = "bucket is required")
        String bucket
) {}
