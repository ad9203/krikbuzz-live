package krikbuzz_backend.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import krikbuzz_backend.ask.AskAnswerSanitizer;

public record AskMatchRequest(
        @NotBlank(message = "Question cannot be blank")
        @Size(max = AskAnswerSanitizer.MAX_QUESTION_LENGTH, message = "Question must be at most 300 characters")
        String question
) {
    public AskMatchRequest {
        question = question != null ? question.trim() : null;
    }
}
