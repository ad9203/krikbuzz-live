package krikbuzz_backend.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * Defines the explicit timezone and Clock for persisted LocalDateTime columns.
 *
 * Current contract:
 * - Persisted JPA LocalDateTime columns (PostgreSQL timestamp without time zone) use IST
 *   (Asia/Kolkata, UTC+05:30) wall-clock semantics to match historical local records.
 * - Runtime/security/rate-limit/telemetry Instant fields remain in UTC.
 * - Do NOT change PERSISTED_ZONE to UTC until an approved Flyway migration converts schema
 *   columns to timestamptz with a verified historical provenance and backup plan.
 */
@Configuration
public class PersistedTimestampConfig {

    public static final String BEAN_NAME = "persistedTimestampClock";
    public static final ZoneId PERSISTED_ZONE = ZoneId.of("Asia/Kolkata");

    @Bean(name = BEAN_NAME)
    public Clock persistedTimestampClock() {
        return Clock.system(PERSISTED_ZONE);
    }

    /**
     * Fallback IST wall-clock helper strictly for JPA @PrePersist callbacks and entity
     * constructors invoked outside Spring-managed service methods.
     */
    public static LocalDateTime nowIst() {
        return LocalDateTime.now(PERSISTED_ZONE);
    }

    /**
     * Interprets a persisted offset-less LocalDateTime strictly as IST (Asia/Kolkata)
     * and converts it to a UTC Instant, independent of the JVM default timezone.
     */
    public static Instant toInstant(LocalDateTime persistedIst) {
        return persistedIst.atZone(PERSISTED_ZONE).toInstant();
    }
}
