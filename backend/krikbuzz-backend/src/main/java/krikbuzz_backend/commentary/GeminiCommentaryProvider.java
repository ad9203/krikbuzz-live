package krikbuzz_backend.commentary;

import krikbuzz_backend.ai.AiHttpClientConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Primary AI ball-by-ball commentary provider using the Google Gemini Developer API.
 * Completely independent from Phase 7 chat moderation prompts, schemas, and parsers.
 */
@Component("geminiCommentaryProvider")
public class GeminiCommentaryProvider implements CommentaryProvider {

    private static final Logger log = LoggerFactory.getLogger(GeminiCommentaryProvider.class);
    private static final Pattern SAFE_MODEL_PATTERN = Pattern.compile("^[a-zA-Z0-9._-]+$");

    static final String SYSTEM_INSTRUCTION =
            "You are a concise cricket commentator. Write exactly one short, natural commentary line " +
            "(under 200 characters) using ONLY the JSON facts provided. " +
            "STRICT RULES: Never invent player names, batter or bowler identities, shot directions, " +
            "venues, crowd reactions, pitch reports, or unrecorded statistics. " +
            "Return strictly a JSON object with key \"commentary\" containing a single plain-text line.";

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final String apiKey;
    private final String model;
    private final String baseUrl;
    private final Duration timeout;
    private final String thinkingLevel;
    private final int maxOutputTokens;

    @Autowired
    public GeminiCommentaryProvider(
            ObjectMapper objectMapper,
            @Qualifier(AiHttpClientConfig.GEMINI_HTTP_CLIENT) HttpClient httpClient,
            @Value("${app.commentary.gemini.api-key:${app.gemini.api-key:}}") String apiKey,
            @Value("${app.commentary.gemini.model:${app.gemini.model:gemini-3.5-flash-lite}}") String model,
            @Value("${app.commentary.gemini.base-url:${app.gemini.base-url:https://generativelanguage.googleapis.com/v1beta}}") String baseUrl,
            @Value("${app.commentary.timeout-ms:6000}") long timeoutMs,
            @Value("${app.commentary.gemini.thinking-level:LOW}") String thinkingLevel,
            @Value("${app.commentary.gemini.max-output-tokens:128}") int maxOutputTokens) {
        this.objectMapper = objectMapper;
        this.apiKey = apiKey != null ? apiKey.trim() : "";
        this.model = model != null ? model.trim() : "";
        this.baseUrl = baseUrl != null ? baseUrl.trim().replaceAll("/+$", "") : "";
        this.timeout = Duration.ofMillis(Math.max(100L, timeoutMs));
        this.thinkingLevel = (thinkingLevel == null || thinkingLevel.isBlank())
                ? "LOW"
                : thinkingLevel.trim().toUpperCase(Locale.ROOT);
        this.maxOutputTokens = Math.max(32, maxOutputTokens);
        this.httpClient = httpClient != null
                ? httpClient
                : HttpClient.newBuilder().connectTimeout(Duration.ofMillis(Math.min(2000L, this.timeout.toMillis()))).build();
        log.info("Gemini commentary provider initialized (apiKeyConfigured={}, model={}, timeoutMs={}, thinkingLevel={}, maxOutputTokens={}).",
                !this.apiKey.isEmpty(), this.model, this.timeout.toMillis(), this.thinkingLevel, this.maxOutputTokens);
    }

    public GeminiCommentaryProvider(
            ObjectMapper objectMapper,
            String apiKey,
            String model,
            String baseUrl,
            long timeoutMs,
            String thinkingLevel,
            int maxOutputTokens) {
        this(objectMapper, null, apiKey, model, baseUrl, timeoutMs, thinkingLevel, maxOutputTokens);
    }

    @Override
    public String providerName() {
        return "gemini";
    }

    @Override
    public boolean isConfigured() {
        return !apiKey.isEmpty() && isValidModelId(model);
    }

    static boolean isValidModelId(String candidate) {
        return candidate != null
                && !candidate.isEmpty()
                && !candidate.contains("..")
                && SAFE_MODEL_PATTERN.matcher(candidate).matches();
    }

    @Override
    public CommentaryResult generate(CommentaryContext context) {
        if (!isConfigured()) {
            log.warn("Commentary generation failed: provider=gemini category=configuration model={}", model);
            throw new CommentaryGenerationException("Gemini commentary provider is not configured");
        }

        String requestBody = buildRequestBody(context);
        URI endpoint = URI.create(baseUrl + "/models/" + model + ":generateContent");

        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(timeout)
                .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .header("x-goog-api-key", apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(requestBody))
                .build();

        long startNanos = System.nanoTime();
        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (HttpTimeoutException ex) {
            log.warn("Commentary generation failed: provider=gemini category=timeout model={} durationMs={}",
                    model, elapsedMs(startNanos));
            throw new CommentaryGenerationException("Gemini commentary request timed out", ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("Commentary generation failed: provider=gemini category=timeout reason=interrupted model={} durationMs={}",
                    model, elapsedMs(startNanos));
            throw new CommentaryGenerationException("Gemini commentary request interrupted", ex);
        } catch (Exception ex) {
            log.warn("Commentary generation failed: provider=gemini category=network errorType={} model={} durationMs={}",
                    ex.getClass().getSimpleName(), model, elapsedMs(startNanos));
            throw new CommentaryGenerationException("Gemini commentary request failed", ex);
        }

        long durationMs = elapsedMs(startNanos);
        int status = response.statusCode();
        if (status != 200) {
            log.warn("Commentary generation failed: provider=gemini category={} httpStatus={} model={} durationMs={}",
                    classifyHttpStatus(status), status, model, durationMs);
            throw new CommentaryGenerationException("Gemini commentary returned HTTP " + status);
        }

        String commentary = parseResponse(response.body(), durationMs);
        log.info("Commentary generated: provider=gemini model={} durationMs={} length={}",
                model, durationMs, commentary.length());
        return new CommentaryResult(commentary, "gemini", model);
    }

    String buildRequestBody(CommentaryContext context) {
        try {
            String factsJson = objectMapper.writeValueAsString(context.toFactMap());

            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "OBJECT");
            schema.put("properties", Map.of("commentary", Map.of("type", "STRING")));
            schema.put("required", List.of("commentary"));

            Map<String, Object> generationConfig = new LinkedHashMap<>();
            generationConfig.put("responseMimeType", "application/json");
            generationConfig.put("responseSchema", schema);
            generationConfig.put("thinkingConfig", Map.of(
                    "thinkingLevel", thinkingLevel,
                    "includeThoughts", false
            ));
            generationConfig.put("maxOutputTokens", maxOutputTokens);
            generationConfig.put("temperature", 0.5);

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("systemInstruction", Map.of(
                    "parts", List.of(Map.of("text", SYSTEM_INSTRUCTION))
            ));
            body.put("contents", List.of(Map.of(
                    "role", "user",
                    "parts", List.of(Map.of("text", factsJson))
            )));
            body.put("generationConfig", generationConfig);

            return objectMapper.writeValueAsString(body);
        } catch (Exception ex) {
            throw new CommentaryGenerationException("Failed to serialize Gemini commentary request", ex);
        }
    }

    String parseResponse(String responseBody, long durationMs) {
        if (responseBody == null || responseBody.isBlank()) {
            throw new CommentaryGenerationException("Gemini returned empty commentary body");
        }
        try {
            JsonNode root = objectMapper.readTree(responseBody);
            JsonNode candidates = root.path("candidates");
            if (!candidates.isArray() || candidates.isEmpty()) {
                log.warn("Commentary generation failed: provider=gemini category=response_parsing reason=no_candidates durationMs={}", durationMs);
                throw new CommentaryGenerationException("Gemini returned no commentary candidates");
            }
            JsonNode parts = candidates.get(0).path("content").path("parts");
            if (!parts.isArray() || parts.isEmpty()) {
                log.warn("Commentary generation failed: provider=gemini category=response_parsing reason=no_parts durationMs={}", durationMs);
                throw new CommentaryGenerationException("Gemini returned no content parts");
            }

            String jsonText = null;
            for (JsonNode part : parts) {
                if (part.path("thought").asBoolean(false)) {
                    continue;
                }
                JsonNode textNode = part.path("text");
                if (!textNode.isMissingNode() && !textNode.isNull() && !textNode.asString().isBlank()) {
                    jsonText = textNode.asString();
                    break;
                }
            }
            if (jsonText == null) {
                throw new CommentaryGenerationException("Gemini returned blank commentary payload");
            }

            JsonNode payload = objectMapper.readTree(jsonText);
            if (!payload.isObject() || !payload.has("commentary")) {
                throw new CommentaryGenerationException("Gemini commentary JSON missing required field");
            }
            return CommentarySanitizer.sanitizeAndValidate(payload.path("commentary").asString(null));
        } catch (CommentaryGenerationException ex) {
            throw ex;
        } catch (Exception ex) {
            log.warn("Commentary generation failed: provider=gemini category=response_parsing errorType={} durationMs={}",
                    ex.getClass().getSimpleName(), durationMs);
            throw new CommentaryGenerationException("Failed to parse Gemini commentary response", ex);
        }
    }

    private static String classifyHttpStatus(int status) {
        if (status == 401 || status == 403) return "authentication";
        if (status == 404) return "unsupported_model";
        if (status == 429) return "quota";
        if (status == 400) return "bad_request";
        if (status >= 500) return "provider_error";
        return "http_error";
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }
}
