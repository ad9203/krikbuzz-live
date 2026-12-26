package krikbuzz_backend.commentary;

public interface CommentaryProvider {

    String providerName();

    boolean isConfigured();

    CommentaryResult generate(CommentaryContext context);
}
