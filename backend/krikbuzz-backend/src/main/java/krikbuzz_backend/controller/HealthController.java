package krikbuzz_backend.controller;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Map;

@RestController
public class HealthController {

    private static final Logger log = LoggerFactory.getLogger(HealthController.class);
    static final int READINESS_QUERY_TIMEOUT_SECONDS = 2;
    private final DataSource dataSource;

    public HealthController(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /**
     * Liveness probe: intentionally does NOT depend on the database.
     */
    @GetMapping("/api/health")
    public Map<String, String> checkHealth() {
        return Map.of("status", "ok");
    }

    /**
     * Readiness probe: executes a lightweight SELECT 1 against PostgreSQL.
     * Never exposes database URLs, credentials, SQL details, or stack traces.
     */
    @GetMapping("/api/health/ready")
    public ResponseEntity<Map<String, String>> checkReadiness() {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement stmt = connection.prepareStatement("SELECT 1")) {
            stmt.setQueryTimeout(READINESS_QUERY_TIMEOUT_SECONDS);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    return ResponseEntity.ok(Map.of("status", "ready"));
                }
            }
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("status", "unavailable"));
        } catch (Exception ex) {
            log.warn("Readiness database check failed (errorType={})", ex.getClass().getSimpleName());
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("status", "unavailable"));
        }
    }
}
