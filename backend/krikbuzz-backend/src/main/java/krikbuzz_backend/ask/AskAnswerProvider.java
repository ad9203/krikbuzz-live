package krikbuzz_backend.ask;

public interface AskAnswerProvider {

    String providerName();

    boolean isConfigured();

    String answer(MatchContextSnapshot snapshot, String sanitizedQuestion);
}
