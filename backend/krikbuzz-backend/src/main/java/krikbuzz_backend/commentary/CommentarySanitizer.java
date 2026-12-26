package krikbuzz_backend.commentary;

/**
 * Validates and normalizes AI-generated cricket commentary lines.
 * Enforces single-line plain text, no control characters, non-empty, and max 220 characters.
 */
public final class CommentarySanitizer {

    public static final int MAX_COMMENTARY_LENGTH = 220;

    private CommentarySanitizer() {
    }

    public static String sanitizeAndValidate(String raw) {
        if (raw == null) {
            throw new CommentaryGenerationException("Commentary output was null");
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
        String normalized = sb.toString().replaceAll("\\s+", " ").trim();
        if (normalized.length() >= 2 && normalized.startsWith("\"") && normalized.endsWith("\"")) {
            normalized = normalized.substring(1, normalized.length() - 1).trim();
        }
        if (normalized.isEmpty()) {
            throw new CommentaryGenerationException("Commentary output was blank");
        }
        if (normalized.length() > MAX_COMMENTARY_LENGTH) {
            throw new CommentaryGenerationException("Commentary output exceeded max length of " + MAX_COMMENTARY_LENGTH);
        }
        return normalized;
    }
}
