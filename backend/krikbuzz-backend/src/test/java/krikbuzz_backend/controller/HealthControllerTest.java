package krikbuzz_backend.controller;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class HealthControllerTest {

    @Test
    void livenessAndReadinessReturnHealthyWhenDatabaseIsReachable() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        PreparedStatement stmt = mock(PreparedStatement.class);
        ResultSet rs = mock(ResultSet.class);

        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.prepareStatement("SELECT 1")).thenReturn(stmt);
        when(stmt.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(true);

        HealthController controller = new HealthController(dataSource);
        assertEquals(Map.of("status", "ok"), controller.checkHealth());

        var ready = controller.checkReadiness();
        assertEquals(HttpStatus.OK, ready.getStatusCode());
        assertEquals(Map.of("status", "ready"), ready.getBody());
        verify(stmt).setQueryTimeout(HealthController.READINESS_QUERY_TIMEOUT_SECONDS);
        verify(rs).close();
        verify(stmt).close();
        verify(connection).close();
    }

    @Test
    void readinessReturns503WithoutLeakingDetailsWhileLivenessStaysOk() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        when(dataSource.getConnection()).thenThrow(
                new SQLException("Connection refused to jdbc:postgresql://secret-host/db password=nope")
        );

        HealthController controller = new HealthController(dataSource);
        // Liveness probe MUST NOT depend on PostgreSQL
        assertEquals(Map.of("status", "ok"), controller.checkHealth());

        var ready = controller.checkReadiness();
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, ready.getStatusCode());
        assertEquals(Map.of("status", "unavailable"), ready.getBody());
        assertFalse(String.valueOf(ready.getBody()).contains("secret"));
        assertFalse(String.valueOf(ready.getBody()).contains("jdbc"));
    }
}
