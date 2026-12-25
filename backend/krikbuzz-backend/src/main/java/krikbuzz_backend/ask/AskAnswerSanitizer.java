package krikbuzz_backend.ask;

/**
 * Validates and sanitizes Ask the Match answers and fan questions.
 * Strips control characters, collapses whitespace, and enforces strict length caps.
 */
public final class AskAnswerSanitizer {

    public static final int MAX_ANSWER_LENGTH = 400;
    public static final int MAX_QUESTION_LENGTH = 300;

    private AskAnswerSanitizer() {
    }

    public static String stripControlChars(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\r' || c == '\n' || c == '\t') {
                sb.append(' ');
            } else if (c >= 0x20 && c != 0x7F) {
                sb.append(c);
            }
        }
        return sb.toString().replaceAll("\\s+", " ").trim();
    }

    public static String sanitizeAndValidateAnswer(String raw) {
        if (raw == null) {
            throw new AskUnavailableException("Ask response was null");
        }
        String normalized = stripControlChars(raw);
        if (normalized.length() >= 2 && normalized.startsWith("\"") && normalized.endsWith("\"")) {
            normalized = normalized.substring(1, normalized.length() - 1).trim();
        }
        if (normalized.isEmpty()) {
            throw new AskUnavailableException("Ask response was blank");
        }
        if (normalized.length() > MAX_ANSWER_LENGTH) {
            throw new AskUnavailableException("Ask response exceeded max length of " + MAX_ANSWER_LENGTH);
        }
        return normalized;
    }
}
