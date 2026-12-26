package krikbuzz_backend.ask;

public class AskUnavailableException extends RuntimeException {
    public AskUnavailableException(String message) {
        super(message);
    }

    public AskUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
