package krikbuzz_backend.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ChatMessageRequest(
        @NotBlank(message = "text is required")
        @Size(max = 500, message = "text must not exceed 500 characters")
        String text
) {
    public ChatMessageRequest {
        text = text != null ? text.trim() : null;
    }
}
