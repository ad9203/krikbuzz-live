package krikbuzz_backend.commentary;

public class CommentaryGenerationException extends RuntimeException {
    public CommentaryGenerationException(String message) {
        super(message);
    }

    public CommentaryGenerationException(String message, Throwable cause) {
        super(message, cause);
    }
}
