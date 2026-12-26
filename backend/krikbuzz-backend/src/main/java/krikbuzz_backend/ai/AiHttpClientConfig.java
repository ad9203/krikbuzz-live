package krikbuzz_backend.ai;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * Shared Java HttpClient beans separated per upstream provider host (Gemini vs Groq).
 *
 * Connection pooling benefits:
 * - Reuses HTTP/2 and TLS keep-alive connections across moderation, Ask, and commentary.
 * - Keeps connect timeout short and independent of per-request response timeouts
 *   (each HttpRequest still enforces its own .timeout(Duration)).
 * - Isolates Gemini pool state from Groq pool state.
 */
@Configuration
public class AiHttpClientConfig {

    public static final String GEMINI_HTTP_CLIENT = "geminiHttpClient";
    public static final String GROQ_HTTP_CLIENT = "groqHttpClient";

    @Bean(name = GEMINI_HTTP_CLIENT)
    public HttpClient geminiHttpClient(
            @Value("${app.ai.connect-timeout-ms:2000}") long connectTimeoutMs) {
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.max(200L, connectTimeoutMs)))
                .build();
    }

    @Bean(name = GROQ_HTTP_CLIENT)
    public HttpClient groqHttpClient(
            @Value("${app.ai.connect-timeout-ms:2000}") long connectTimeoutMs) {
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.max(200L, connectTimeoutMs)))
                .build();
    }
}
