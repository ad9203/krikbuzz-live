package krikbuzz_backend.config;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.InputStream;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ApplicationPropertiesDefaultsTest {

    @Test
    void sqlLoggingDefaultsToFalseViaEnvironmentPlaceholders() throws Exception {
        Properties props = new Properties();
        try (InputStream in = new ClassPathResource("application.properties").getInputStream()) {
            props.load(in);
        }
        assertEquals("${JPA_SHOW_SQL:false}", props.getProperty("spring.jpa.show-sql"));
        assertEquals("${JPA_FORMAT_SQL:false}", props.getProperty("spring.jpa.properties.hibernate.format_sql"));
    }

    @Test
    void productionHardeningDefaultsAreEnvironmentOverridableAndSafe() throws Exception {
        Properties props = new Properties();
        try (InputStream in = new ClassPathResource("application.properties").getInputStream()) {
            props.load(in);
        }
        assertEquals("${PORT:8080}", props.getProperty("server.port"));
        assertEquals("graceful", props.getProperty("server.shutdown"));
        assertEquals("${SHUTDOWN_TIMEOUT:15s}", props.getProperty("spring.lifecycle.timeout-per-shutdown-phase"));
        assertEquals("never", props.getProperty("server.error.include-stacktrace"));
        assertEquals("never", props.getProperty("server.error.include-message"));
        assertEquals("never", props.getProperty("server.error.include-binding-errors"));
        assertEquals("false", props.getProperty("server.error.include-exception"));
        assertEquals("${DB_POOL_MAX_SIZE:8}", props.getProperty("spring.datasource.hikari.maximum-pool-size"));
        assertEquals("${DB_POOL_MIN_IDLE:1}", props.getProperty("spring.datasource.hikari.minimum-idle"));
        assertEquals("${DB_POOL_CONNECTION_TIMEOUT_MS:10000}", props.getProperty("spring.datasource.hikari.connection-timeout"));
        assertEquals("${DB_POOL_MAX_LIFETIME_MS:1800000}", props.getProperty("spring.datasource.hikari.max-lifetime"));
        assertEquals("UTC", props.getProperty("spring.jackson.time-zone"));
        assertEquals("${WS_MAX_CONNECTIONS:200}", props.getProperty("app.ws.max-connections"));
        assertEquals("${AUTH_RATE_LIMIT_MAX:20}", props.getProperty("app.auth.rate-limit.max-requests"));
        assertEquals("${AUTH_RATE_LIMIT_WINDOW_SECONDS:60}", props.getProperty("app.auth.rate-limit.window-seconds"));
        assertEquals("${AUTH_RATE_LIMIT_MAX_KEYS:10000}", props.getProperty("app.auth.rate-limit.max-tracked-keys"));
        assertEquals("${COMMENTARY_MIN_INTERVAL_MS:5000}", props.getProperty("app.commentary.min-interval-ms"));
    }
}
