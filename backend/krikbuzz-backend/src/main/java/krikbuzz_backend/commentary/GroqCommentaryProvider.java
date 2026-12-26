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
 * Secondary AI ball-by-ball commentary provider using Groq's general text model (openai/gpt-oss-20b).
 * Strictly separate from Phase 7 chat moderation (never uses safeguard model or moderation parser).
 */
@Component("groqCommentaryProvider")
public class GroqCommentaryProvider implements CommentaryProvider {

    private static final Logger log = LoggerFactory.getLogger(GroqCommentaryProvider.class);
    private static final Pattern SAFE_MODEL_PATTERN = Pattern.compile("^[a-zA-Z0-9._-]+(?:/[a-zA-Z0-9._-]+)*$");

    static final String SYSTEM_INSTRUCTION =
            "You are a concise cricket commentator. Write exactly one short, natural commentary line " +
            "(under 200 characters) using ONLY the JSON facts provided. " +
            "STRICT RULES: Never invent player names, batter or bowler identities, shot directions, " +
            "venues, crowd reactions, pitch reports, or unrecorded statistics. " +
            "Respond strictly with a JSON object containing key \"commentary\" set to a single plain-text line.";

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final String apiKey;
    private final String model;
    private final String baseUrl;
    private final Duration timeout;
    private final String reasoningEffort;
    private final int maxCompletionTokens;

    @Autowired
    public GroqCommentaryProvider(
            ObjectMapper objectMapper,
            @Qualifier(AiHttpClientConfig.GROQ_HTTP_CLIENT) HttpClient httpClient,
            @Value("${app.commentary.groq.api-key:${app.groq.api-key:}}") String apiKey,
            @Value("${app.commentary.groq.model:openai/gpt-oss-20b}") String model,
            @Value("${app.commentary.groq.base-url:${app.groq.base-url:https://api.groq.com/openai/v1}}") String baseUrl,
            @Value("${app.commentary.timeout-ms:6000}") long timeoutMs,
            @Value("${app.commentary.groq.reasoning-effort:low}") String reasoningEffort,
            @Value("${app.commentary.groq.max-completion-tokens:256}") int maxCompletionTokens) {
        this.objectMapper = objectMapper;
        this.apiKey = apiKey != null ? apiKey.trim() : "";
        this.model = model != null ? model.trim() : "";
        this.baseUrl = baseUrl != null ? baseUrl.trim().replaceAll("/+$", "") : "";
        this.timeout = Duration.ofMillis(Math.max(100L, timeoutMs));
        this.reasoningEffort = (reasoningEffort == null || reasoningEffort.isBlank())
                ? "low"
                : reasoningEffort.trim().toLowerCase(Locale.ROOT);
        this.maxCompletionTokens = Math.max(32, maxCompletionTokens);
        this.httpClient = httpClient != null
                ? httpClient
                : HttpClient.newBuilder().connectTimeout(Duration.ofMillis(Math.min(2000L, this.timeout.toMillis()))).build();
        log.info("Groq commentary provider initialized (apiKeyConfigured={}, model={}, timeoutMs={}, reasoningEffort={}, maxCompletionTokens={}).",
                !this.apiKey.isEmpty(), this.model, this.timeout.toMillis(), this.reasoningEffort, this.maxCompletionTokens);
    }

    public GroqCommentaryProvider(
            ObjectMapper objectMapper,
            String apiKey,
            String model,
            String baseUrl,
            long timeoutMs,
            String reasoningEffort,
            int maxCompletionTokens) {
        this(objectMapper, null, apiKey, model, baseUrl, timeoutMs, reasoningEffort, maxCompletionTokens);
    }

    @Override
    public String providerName() {
        return "groq";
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
            log.warn("Commentary generation failed: provider=groq category=configuration model={}", model);
            throw new CommentaryGenerationException("Groq commentary provider is not configured");
        }

        String requestBody = buildRequestBody(context);
        URI endpoint = URI.create(baseUrl + "/chat/completions");

        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(timeout)
                .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(requestBody))
                .build();

        long startNanos = System.nanoTime();
        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (HttpTimeoutException ex) {
            log.warn("Commentary generation failed: provider=groq category=timeout model={} durationMs={}",
                    model, elapsedMs(startNanos));
            throw new CommentaryGenerationException("Groq commentary request timed out", ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("Commentary generation failed: provider=groq category=timeout reason=interrupted model={} durationMs={}",
                    model, elapsedMs(startNanos));
            throw new CommentaryGenerationException("Groq commentary request interrupted", ex);
        } catch (Exception ex) {
            log.warn("Commentary generation failed: provider=groq category=network errorType={} model={} durationMs={}",
                    ex.getClass().getSimpleName(), model, elapsedMs(startNanos));
            throw new CommentaryGenerationException("Groq commentary request failed", ex);
        }

        long durationMs = elapsedMs(startNanos);
        int status = response.statusCode();
        if (status != 200) {
            log.warn("Commentary generation failed: provider=groq category={} httpStatus={} model={} durationMs={}",
                    classifyHttpStatus(status), status, model, durationMs);
            throw new CommentaryGenerationException("Groq commentary returned HTTP " + status);
        }

        String commentary = parseResponse(response.body(), durationMs);
        log.info("Commentary generated: provider=groq model={} durationMs={} length={}",
                model, durationMs, commentary.length());
        return new CommentaryResult(commentary, "groq", model);
    }

    String buildRequestBody(CommentaryContext context) {
        try {
            String factsJson = objectMapper.writeValueAsString(context.toFactMap());

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", model);
            body.put("messages", List.of(
                    Map.of("role", "system", "content", SYSTEM_INSTRUCTION),
                    Map.of("role", "user", "content", factsJson)
            ));
            body.put("response_format", Map.of("type", "json_object"));
            body.put("reasoning_effort", reasoningEffort);
            body.put("max_completion_tokens", maxCompletionTokens);
            body.put("temperature", 0.5);

            return objectMapper.writeValueAsString(body);
        } catch (Exception ex) {
            throw new CommentaryGenerationException("Failed to serialize Groq commentary request", ex);
        }
    }

    String parseResponse(String responseBody, long durationMs) {
        if (responseBody == null || responseBody.isBlank()) {
            throw new CommentaryGenerationException("Groq returned empty commentary body");
        }
        try {
            JsonNode root = objectMapper.readTree(responseBody);
            JsonNode choices = root.path("choices");
            if (!choices.isArray() || choices.isEmpty()) {
                log.warn("Commentary generation failed: provider=groq category=response_parsing reason=no_choices durationMs={}", durationMs);
                throw new CommentaryGenerationException("Groq returned no choices");
            }
            JsonNode contentNode = choices.get(0).path("message").path("content");
            if (contentNode.isMissingNode() || contentNode.isNull() || contentNode.asString().isBlank()) {
                throw new CommentaryGenerationException("Groq returned blank commentary content");
            }
            JsonNode payload = objectMapper.readTree(contentNode.asString());
            if (!payload.isObject() || !payload.has("commentary")) {
                throw new CommentaryGenerationException("Groq commentary JSON missing required field");
            }
            return CommentarySanitizer.sanitizeAndValidate(payload.path("commentary").asString(null));
        } catch (CommentaryGenerationException ex) {
            throw ex;
        } catch (Exception ex) {
            log.warn("Commentary generation failed: provider=groq category=response_parsing errorType={} durationMs={}",
                    ex.getClass().getSimpleName(), durationMs);
            throw new CommentaryGenerationException("Failed to parse Groq commentary response", ex);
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
